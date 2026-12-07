<#
.SYNOPSIS
  ONE-TIME Azure setup for the GitHub Actions deployment (.github/workflows/deploy.yml).

.DESCRIPTION
  Creates: resource group, container registry, Container Apps environment, the two apps (bff + web)
  and a service principal that GitHub uses to deploy. After it finishes it prints the three values to
  put into GitHub. Safe to re-run: existing resources are reused.

  Prerequisites:  Azure CLI installed (winget install Microsoft.AzureCLI) and `az login` done against
  the burner subscription.

  The apps start with a placeholder image; the first push to main replaces it with your code.

.EXAMPLE
  .\setup.ps1 -Name tracker123
#>
param(
    # Used to build resource names. Lowercase letters/digits only; the registry name must be globally unique.
    [Parameter(Mandatory)][ValidatePattern('^[a-z0-9]{3,18}$')][string]$Name,
    [string]$Location = 'eastus',
    # MOCK = built-in sample data, needs no keys. LIVE = real MTA / Transit.land feeds.
    [ValidateSet('MOCK', 'LIVE')][string]$DataSourceMode = 'MOCK',
    # Only used with -DataSourceMode LIVE. Stored as a Container Apps secret, never in the repo.
    [string]$TransitLandApiKey = ''
)

$ErrorActionPreference = 'Stop'
$rg = "rg-$Name"
$acr = "acr$Name"
$envName = "cae-$Name"
$placeholder = 'mcr.microsoft.com/k8se/quickstart:latest'

function Az { & az @args; if ($LASTEXITCODE -ne 0) { throw "az $($args -join ' ') failed" } }

if (-not (Get-Command az -ErrorAction SilentlyContinue)) { throw 'Azure CLI not found. Install it: winget install Microsoft.AzureCLI' }
$account = az account show --output json 2>$null | ConvertFrom-Json
if (-not $account) { throw 'Not signed in. Run: az login' }
Write-Host "Subscription: $($account.name) ($($account.id))" -ForegroundColor Cyan
if ($DataSourceMode -eq 'LIVE' -and -not $TransitLandApiKey) { Write-Warning 'LIVE without -TransitLandApiKey: bus data will fall back to the key in application.yml.' }

Write-Host '1/6 Registering resource providers (one-off, can take a minute)...'
foreach ($p in 'Microsoft.App', 'Microsoft.OperationalInsights', 'Microsoft.ContainerRegistry') { Az provider register --namespace $p --wait }

Write-Host '2/6 Resource group + registry...'
Az group create --name $rg --location $Location --output none
Az acr create --resource-group $rg --name $acr --sku Basic --admin-enabled true --output none
$acrUser = az acr credential show --name $acr --query username --output tsv
$acrPass = az acr credential show --name $acr --query 'passwords[0].value' --output tsv

Write-Host '3/6 Container Apps environment...'
Az containerapp env create --resource-group $rg --name $envName --location $Location --output none

Write-Host '4/6 Backend app (internal only: not reachable from the internet)...'
$bffEnv = @("DATA_SOURCE_MODE=$DataSourceMode", 'CORS_ORIGINS=*')
$bffSecrets = @()
if ($TransitLandApiKey) { $bffSecrets = @('--secrets', "tlkey=$TransitLandApiKey"); $bffEnv += 'TRANSIT_LAND_API_KEY=secretref:tlkey' }
Az containerapp create --resource-group $rg --name bff --environment $envName --image $placeholder `
    --registry-server "$acr.azurecr.io" --registry-username $acrUser --registry-password $acrPass `
    --target-port 8080 --ingress internal --cpu 1 --memory 2Gi --min-replicas 1 --max-replicas 1 `
    @bffSecrets --env-vars @bffEnv --output none

Write-Host '5/6 Frontend app (public)...'
Az containerapp create --resource-group $rg --name web --environment $envName --image $placeholder `
    --registry-server "$acr.azurecr.io" --registry-username $acrUser --registry-password $acrPass `
    --target-port 80 --ingress external --cpu 0.5 --memory 1Gi --min-replicas 1 --max-replicas 1 --output none

Write-Host '6/6 Service principal for GitHub (Contributor on this resource group only)...'
$subId = $account.id
$creds = az ad sp create-for-rbac --name "sp-$Name-github" --role contributor `
    --scopes "/subscriptions/$subId/resourceGroups/$rg" --json-auth 2>$null
if ($LASTEXITCODE -ne 0 -or -not $creds) {
    throw ("Could not create the service principal (your burner tenant may block app registrations).`n" +
           'Ask for Application Developer rights, or deploy manually - see deploy/azure/README.md.')
}

Write-Host "`n================  DONE  ================" -ForegroundColor Green
Write-Host "Add these in GitHub: repo > Settings > Secrets and variables > Actions`n"
Write-Host 'SECRETS  (New repository secret)' -ForegroundColor Yellow
Write-Host '  AZURE_CREDENTIALS = (the JSON below, whole block)'
Write-Host ($creds -join "`n")
Write-Host "`nVARIABLES  (Variables tab > New repository variable)" -ForegroundColor Yellow
Write-Host "  AZURE_RESOURCE_GROUP = $rg"
Write-Host "  AZURE_ACR_NAME       = $acr"
Write-Host "`nThen push to main (or Actions > Build and deploy to Azure > Run workflow)." -ForegroundColor Green
Write-Host "To delete everything later:  az group delete --name $rg --yes --no-wait   (and: az ad sp delete --id <clientId above>)"
