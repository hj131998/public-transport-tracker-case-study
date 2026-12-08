# Deploy to Azure with GitHub Actions

Push to `main` and GitHub builds both Docker images in Azure and rolls them out. Two Container Apps:

```
Browser ─► web  (nginx + React, public)  ─ /api/* ─►  bff  (Spring Boot, internal only)
```

## Files

| File | Purpose |
|------|---------|
| `.github/workflows/deploy.yml` | The pipeline: on push to `main`, build `bff` and `web` images, update both apps |
| `backend/transport-tracker-bff/Dockerfile` | Maven builds the jar, then a small Java 17 runtime image runs it |
| `frontend/Dockerfile` | Node builds the React app, then nginx serves it |
| `frontend/nginx.conf.template` | nginx config; the backend address comes from `BACKEND_URL` / `BACKEND_HOST` |
| `*/.dockerignore` | Keeps `node_modules` / `target` out of the build |
| `deploy/azure/setup.ps1` | One-time creation of the Azure resources and the GitHub login identity |

## Azure resources (all in one resource group)

| Resource | Name | Purpose |
|----------|------|---------|
| Resource group | `rg-<name>` | Holds everything; one delete removes it all |
| Container registry (Basic) | `acr<name>` | Stores the two images |
| Container Apps environment | `cae-<name>` | Shared network for the apps; comes with a Log Analytics workspace |
| Container app `bff` | | Backend, internal only, 1 CPU / 2 GiB, exactly one replica (in-memory cache) |
| Container app `web` | | Frontend, public HTTPS address |
| User-assigned managed identity | `id-<name>-github` | What GitHub Actions logs in as; Contributor on this resource group only |

**How GitHub logs in:** OpenID Connect. The managed identity has a *federated credential* that trusts tokens GitHub issues for this repository's `main` branch. GitHub stores no password or secret, only IDs. A managed identity is a normal Azure resource, so this works in tenants that block app registrations and service principals.

## Set up (once)

1. Install the CLI and sign in to the burner subscription:
   ```powershell
   winget install Microsoft.AzureCLI      # reopen the terminal afterwards
   az login
   ```
2. Create everything (any short name; it is lowercased and must be unique because it names the registry):
   ```powershell
   .\deploy\azure\setup.ps1 -Name tracker123
   ```
   Safe to re-run: existing resources are reused. It prints five values at the end.
3. In GitHub, open **Settings > Secrets and variables > Actions > Variables** tab and add, as repository variables:
   `AZURE_CLIENT_ID`, `AZURE_TENANT_ID`, `AZURE_SUBSCRIPTION_ID`, `AZURE_RESOURCE_GROUP`, `AZURE_ACR_NAME`.

## Deploy (every time)

The workflow must be on `main`. Merge your branch into `main` (pull request, or `git merge` + `git push origin main`); every push to `main` deploys.

Watch it in the repo's **Actions** tab. The last step prints the site address.
You can also click **Actions > Build and deploy to Azure > Run workflow** to redeploy without a commit (the button appears once the workflow is on `main`).

## Test

1. `https://<address>/api/v1/health` shows `{"status":"UP",...}`.
2. Open `https://<address>/`:
   * Dashboard > **Subway** > **L**: trains listed and drawn on the map.
   * **Routes** tab: From `times sq`, To `times sq` (choose the 7 entry): transfer cards of about 3 min.
   * **Live Map** tab > Subway: 🚇 markers.

`setup.ps1` defaults to `MOCK` data so it needs no API keys (you will see the "Offline" badge). For real feeds, create a new deployment with
`.\deploy\azure\setup.ps1 -Name tracker456 -DataSourceMode LIVE -TransitLandApiKey <your key>`, or change the existing app:
`az containerapp update -g rg-tracker123 -n bff --set-env-vars DATA_SOURCE_MODE=LIVE`.

## Deploy from your laptop instead (no GitHub)

```powershell
$rg = 'rg-tracker123'; $acr = 'acrtracker123'; $tag = Get-Date -Format yyyyMMddHHmm
az acr build -r $acr -t "bff:$tag" backend/transport-tracker-bff
az acr build -r $acr -t "web:$tag" frontend
az containerapp update -g $rg -n bff --image "$acr.azurecr.io/bff:$tag"
$fqdn = az containerapp show -g $rg -n bff --query properties.configuration.ingress.fqdn -o tsv
az containerapp update -g $rg -n web --image "$acr.azurecr.io/web:$tag" --set-env-vars "BACKEND_URL=https://$fqdn" "BACKEND_HOST=$fqdn"
az containerapp show -g $rg -n web --query properties.configuration.ingress.fqdn -o tsv
```

## Clean up

```powershell
az group delete --name rg-tracker123 --yes --no-wait
```

This also deletes the managed identity and its GitHub trust.

## If something goes wrong

| Symptom | Likely cause |
|---------|--------------|
| `setup.ps1` fails at the role assignment | Your account cannot assign roles (needs Owner or User Access Administrator). Deploy from your laptop instead (above). |
| Workflow fails at "Log in to Azure" with `AADSTS70021` / "no matching federated identity record" | The run is not from `main` of the repository named in setup's output, or the repo was renamed. Re-run setup with `-GitHubRepo owner/repo` / `-Branch`. |
| Workflow fails at "Log in to Azure" saying a value is missing | One of `AZURE_CLIENT_ID`, `AZURE_TENANT_ID`, `AZURE_SUBSCRIPTION_ID` not set as a **variable** (not a secret). |
| Workflow fails at `az acr build` | `AZURE_ACR_NAME` / `AZURE_RESOURCE_GROUP` missing, or the role assignment is still propagating (wait a few minutes, re-run). |
| Site loads but data calls fail (502) | The backend is still starting (it loads about 560k GTFS rows, roughly 30-60 s) or crashed: `az containerapp logs show -g rg-tracker123 -n bff --follow`. |
| First run is slow | Maven downloads dependencies inside the build. Later builds are faster. |

## Notes

* No secrets in the repo or in GitHub: login is OIDC; the identity can only touch this one resource group. The backend is not reachable from the internet; only the frontend is.
* Images are tagged with the commit SHA, so you can roll back by redeploying an older tag.
* The backend keeps its cache in memory, so it is pinned to one replica.
