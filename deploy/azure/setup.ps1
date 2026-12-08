<#
.SYNOPSIS
  ONE-TIME Azure setup for the GitHub Actions deployment (.github/workflows/deploy.yml).

.DESCRIPTION
  Creates (or reuses, if they already exist):
    resource group, container registry, Container Apps environment, the two apps (bff + web),
    and a user-assigned managed identity that GitHub Actions logs in as.

  GitHub login uses OpenID Connect (OIDC): the managed identity trusts tokens that GitHub issues for
  this repository's main branch (a "federated credential"). GitHub therefore stores no password or
  secret, only three IDs. A managed identity is an ordinary Azure resource, so this works even when
  the tenant blocks app registrations / service principals.

  At the end it prints the five GitHub variables to set. Safe to re-run.

  Prerequisites:  Azure CLI installed (winget install Microsoft.AzureCLI) and `az login` done against
  the burner subscription.

  The apps start with a placeholder image; the first push to main replaces it with your code.

.EXAMPLE
  .\setup.ps1 -Name tracker123
#>
param(
    # Used to build resource names: 3-18 letters/digits, converted to lowercase (Azure requires lowercase
    # for Container Apps). The registry name (acr<name>) must be globally unique.
    [Parameter(Mandatory)][ValidatePattern('^[a-zA-Z0-9]{3,18}$')][string]$Name,
    [string]$Location = 'eastus',
    # MOCK = built-in sample data, needs no keys. LIVE = real MTA / Transit.land feeds.
    [ValidateSet('MOCK', 'LIVE')][string]$DataSourceMode = 'MOCK',
    # Only used with -DataSourceMode LIVE. Stored as a Container Apps secret, never in the repo.
    [string]$TransitLandApiKey = '',
    # owner/repo on GitHub. Default: read from this repository's "origin" remote.
    [string]$GitHubRepo = '',
    # Branch whose workflow runs may deploy (must match the trigger in deploy.yml).
    [string]$Branch = 'main'
)

$ErrorActionPreference = 'Stop'
$Name = $Name.ToLowerInvariant()
$rg = "rg-$Name"
$acr = "acr$Name"
$envName = "cae-$Name"
$identityName = "id-$Name-github"
$placeholder = 'mcr.microsoft.com/k8se/quickstart:latest'

# Resolve the real Azure CLI executable once (az.cmd on Windows).
$azExe = (Get-Command az -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1).Source
if (-not $azExe) { throw 'Azure CLI not found. Install it: winget install Microsoft.AzureCLI (then reopen the terminal)' }

# Runs the Azure CLI, returns its standard output, throws if it fails.
# - Named Invoke-AzCli, not "Az": PowerShell names are case-insensitive, so a function called Az
#   would call itself instead of the CLI (endless recursion).
# - stderr is NOT redirected: az prints warnings there, and Windows PowerShell turns redirected
#   stderr into terminating errors under $ErrorActionPreference = 'Stop'. Left alone, warnings and
#   error messages simply appear on screen.
function Invoke-AzCli {
    $previous = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try {
        $output = & $azExe @args
        $exitCode = $LASTEXITCODE
    } finally {
        $ErrorActionPreference = $previous
    }
    if ($exitCode -ne 0) { throw "az $($args -join ' ') failed (exit code $exitCode)" }
    return $output
}

# True if an az "show"/"list" command succeeds with output. Its error output is discarded on purpose:
# "not found" is the expected answer when a resource does not exist yet.
function Test-AzExists {
    $previous = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try {
        $output = & $azExe @args 2>$null
        return ($LASTEXITCODE -eq 0 -and "$output".Trim().Length -gt 0)
    } finally {
        $ErrorActionPreference = $previous
    }
}

# ── GitHub repository (for the OIDC trust) ────────────────────────────────────
if (-not $GitHubRepo) {
    $remote = (& git -C $PSScriptRoot remote get-url origin 2>$null)
    if ("$remote" -match 'github\.com[:/]([^/]+)/([^/]+?)(\.git)?/?$') { $GitHubRepo = "$($Matches[1])/$($Matches[2])" }
}
if (-not $GitHubRepo) { throw 'Could not read the GitHub repository from git. Pass it explicitly: -GitHubRepo owner/repo' }

try { $account = (Invoke-AzCli account show --output json) -join "`n" | ConvertFrom-Json }
catch { throw 'Not signed in to Azure. Run: az login' }
Write-Host "Subscription: $($account.name) ($($account.id))" -ForegroundColor Cyan
Write-Host "Resource names: $rg, $acr, $envName, apps bff + web, identity $identityName, region $Location" -ForegroundColor Cyan
Write-Host "GitHub: deployments allowed from $GitHubRepo, branch $Branch" -ForegroundColor Cyan
if ($DataSourceMode -eq 'LIVE' -and -not $TransitLandApiKey) { Write-Warning 'LIVE without -TransitLandApiKey: bus data will fall back to the key in application.yml.' }

Write-Host '0/7 Container Apps CLI extension...'
Invoke-AzCli extension add --name containerapp --upgrade --only-show-errors | Out-Null

Write-Host '1/7 Resource providers (one-off, can take a minute)...'
foreach ($p in 'Microsoft.App', 'Microsoft.OperationalInsights', 'Microsoft.ContainerRegistry', 'Microsoft.ManagedIdentity') {
    Invoke-AzCli provider register --namespace $p --wait | Out-Null
}

Write-Host '2/7 Resource group + registry...'
Invoke-AzCli group create --name $rg --location $Location --output none | Out-Null
if (Test-AzExists acr show --resource-group $rg --name $acr --query id --output tsv) {
    Write-Host "      registry $acr exists, reusing"
} else {
    Invoke-AzCli acr create --resource-group $rg --name $acr --sku Basic --admin-enabled true --output none | Out-Null
}
$acrUser = (Invoke-AzCli acr credential show --name $acr --query username --output tsv | Select-Object -First 1).Trim()
$acrPass = (Invoke-AzCli acr credential show --name $acr --query 'passwords[0].value' --output tsv | Select-Object -First 1).Trim()

Write-Host '3/7 Container Apps environment (a few minutes when new)...'
if (Test-AzExists containerapp env show --resource-group $rg --name $envName --query id --output tsv) {
    Write-Host "      environment $envName exists, reusing"
} else {
    Invoke-AzCli containerapp env create --resource-group $rg --name $envName --location $Location --output none | Out-Null
}

Write-Host '4/7 Backend app (internal only: not reachable from the internet)...'
if (Test-AzExists containerapp show --resource-group $rg --name bff --query id --output tsv) {
    Write-Host '      app bff exists, reusing (the pipeline sets its image)'
} else {
    $bffEnv = @("DATA_SOURCE_MODE=$DataSourceMode", 'CORS_ORIGINS=*')
    $bffSecrets = @()
    if ($TransitLandApiKey) { $bffSecrets = @('--secrets', "tlkey=$TransitLandApiKey"); $bffEnv += 'TRANSIT_LAND_API_KEY=secretref:tlkey' }
    Invoke-AzCli containerapp create --resource-group $rg --name bff --environment $envName --image $placeholder `
        --registry-server "$acr.azurecr.io" --registry-username $acrUser --registry-password $acrPass `
        --target-port 8080 --ingress internal --cpu 1 --memory 2Gi --min-replicas 1 --max-replicas 1 `
        @bffSecrets --env-vars @bffEnv --output none | Out-Null
}

Write-Host '5/7 Frontend app (public)...'
if (Test-AzExists containerapp show --resource-group $rg --name web --query id --output tsv) {
    Write-Host '      app web exists, reusing (the pipeline sets its image)'
} else {
    Invoke-AzCli containerapp create --resource-group $rg --name web --environment $envName --image $placeholder `
        --registry-server "$acr.azurecr.io" --registry-username $acrUser --registry-password $acrPass `
        --target-port 80 --ingress external --cpu 0.5 --memory 1Gi --min-replicas 1 --max-replicas 1 --output none | Out-Null
}

Write-Host '6/7 Managed identity for GitHub, with Contributor on this resource group only...'
$identity = (Invoke-AzCli identity create --resource-group $rg --name $identityName --location $Location --output json) -join "`n" | ConvertFrom-Json
$rgScope = "/subscriptions/$($account.id)/resourceGroups/$rg"
if (Test-AzExists role assignment list --assignee $identity.principalId --role Contributor --scope $rgScope --query '[0].id' --output tsv) {
    Write-Host '      role assignment exists, reusing'
} else {
    # Object id + principal type: avoids a directory lookup, which can fail for a few seconds after the identity is created
    $assigned = $false
    for ($attempt = 1; $attempt -le 6 -and -not $assigned; $attempt++) {
        try {
            Invoke-AzCli role assignment create --assignee-object-id $identity.principalId --assignee-principal-type ServicePrincipal `
                --role Contributor --scope $rgScope --output none | Out-Null
            $assigned = $true
        } catch {
            if ($attempt -eq 6) { throw }
            Write-Host "      identity not visible yet, retrying in 10 s ($attempt/5)..."
            Start-Sleep -Seconds 10
        }
    }
}

Write-Host '7/7 Trust GitHub Actions runs on this repository branch (OIDC federated credential)...'
$subject = "repo:${GitHubRepo}:ref:refs/heads/$Branch"
$credName = 'github-' + ($Branch -replace '[^A-Za-z0-9-]', '-')
if (Test-AzExists identity federated-credential show --resource-group $rg --identity-name $identityName --name $credName --query id --output tsv) {
    Write-Host "      federated credential $credName exists, reusing"
} else {
    Invoke-AzCli identity federated-credential create --resource-group $rg --identity-name $identityName --name $credName `
        --issuer 'https://token.actions.githubusercontent.com' --subject $subject --audiences 'api://AzureADTokenExchange' --output none | Out-Null
}

Write-Host "`n================  DONE  ================" -ForegroundColor Green
Write-Host "In GitHub: repo > Settings > Secrets and variables > Actions > Variables tab > New repository variable"
Write-Host "(no secrets are needed: these are IDs, not passwords)`n" -ForegroundColor Yellow
Write-Host "  AZURE_CLIENT_ID       = $($identity.clientId)"
Write-Host "  AZURE_TENANT_ID       = $($account.tenantId)"
Write-Host "  AZURE_SUBSCRIPTION_ID = $($account.id)"
Write-Host "  AZURE_RESOURCE_GROUP  = $rg"
Write-Host "  AZURE_ACR_NAME        = $acr"
Write-Host "`nDeploys are accepted only from: $subject" -ForegroundColor Cyan
Write-Host "Then merge to $Branch and push (or Actions > Build and deploy to Azure > Run workflow)." -ForegroundColor Green
Write-Host "To delete everything later:  az group delete --name $rg --yes --no-wait"
