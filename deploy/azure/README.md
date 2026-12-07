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
| `deploy/azure/setup.ps1` | One-time creation of the Azure resources |

## Set up (once)

1. Install the CLI and sign in to the burner subscription:
   ```powershell
   winget install Microsoft.AzureCLI      # reopen the terminal afterwards
   az login
   ```
2. Create everything (pick any short lowercase name; it must be unique because it names the registry):
   ```powershell
   .\deploy\azure\setup.ps1 -Name tracker123
   ```
   It prints one JSON block and two names.
3. In GitHub, open **Settings > Secrets and variables > Actions**:
   * **Secrets** tab: new secret `AZURE_CREDENTIALS` = the JSON block.
   * **Variables** tab: `AZURE_RESOURCE_GROUP` and `AZURE_ACR_NAME` = the two names printed.

## Deploy (every time)

```powershell
git add . ; git commit -m "my change" ; git push origin main
```

Watch it in the repo's **Actions** tab. The last step prints the site address.
You can also click **Actions > Build and deploy to Azure > Run workflow** to redeploy without a commit.

## Test

1. `https://<address>/api/v1/health` shows `{"status":"UP",...}`.
2. Open `https://<address>/`:
   * Dashboard > **Subway** > **L**: trains listed and drawn on the map.
   * **Routes** tab: From `times sq`, To `times sq` (choose the 7 entry): transfer cards of about 3 min.
   * **Live Map** tab > Subway: 🚇 markers.

`setup.ps1` defaults to `MOCK` data so it needs no API keys (you will see the "Offline" badge). For real feeds:
`.\deploy\azure\setup.ps1 -Name tracker123 -DataSourceMode LIVE -TransitLandApiKey <your key>`.

## Clean up

```powershell
az group delete --name rg-tracker123 --yes --no-wait
```

## If something goes wrong

| Symptom | Likely cause |
|---------|--------------|
| `setup.ps1` stops at the service principal step | The burner tenant blocks app registrations. Ask for the *Application Developer* role, or create resources by hand and deploy with `az acr build` + `az containerapp update` from your laptop. |
| Workflow fails at "Log in to Azure" | `AZURE_CREDENTIALS` missing or not the whole JSON block. |
| Workflow fails at `az acr build` | `AZURE_ACR_NAME` / `AZURE_RESOURCE_GROUP` variables missing or misspelled. |
| Site loads but data calls fail (502) | The backend is still starting (it loads about 560k GTFS rows, roughly 30-60 s) or crashed: `az containerapp logs show -g rg-tracker123 -n bff --follow`. |
| First run is slow | Maven downloads dependencies inside the build. Later builds are faster. |

## Notes

* Secrets: the pipeline stores no keys in the repo. The service principal can only touch this one resource group. The backend is not reachable from the internet; only the frontend is.
* Images are tagged with the commit SHA, so you can roll back by redeploying an older tag.
* The backend keeps its cache in memory, so it is pinned to one replica.
