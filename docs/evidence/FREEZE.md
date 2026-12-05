# Freeze record

Team Cosmic Quartet · CHA-BAGAN OPS AI · AI Builders Hackathon 2026

## Code freeze commit

`12823b02a68696d0aabad660ea7db78d984d6a8a` (`12823b0`), `feat(admin): load a dataset folder at runtime (POST /admin/dataset) and from the Scenario Runner`.

All code, tests, fixtures and config are frozen at this commit. The commit that adds this file (and fills the hash in the README) changes documentation only and is the one tagged `freeze-final`.

## Test evidence (recorded, not re-run during freeze prep)

| Check | Result | Commit |
|---|---|---|
| `./mvnw verify` (full, with ArchUnit and golden acceptance tests) | green: 242 app tests + 117 core tests | `12823b0` (dataset-switch commit) |
| `scripts/sweep.sh` (scenarios through the real API), both reasoning modes | green: 145/145 in each mode | `5f9861d` (`feat(b5): Git remediation adapter behind the Remediation port`) |

Freeze prep deliberately did not run `./mvnw verify` again. The figures above were taken from the last full runs by the team.

## Freeze checks done on this commit

| Check | Result |
|---|---|
| Working tree clean, `main` equal to `origin/main` after pull | yes (`12823b0`) |
| Tracked env-like files | `.env.example` (placeholders: `CHANGE_ME`), `frontend/.env.development`, `frontend/.env.production` (only `VITE_USE_MOCKS`, `VITE_API_BASE`, no secrets) |
| `.env` and `frontend/.env.development.local` | git-ignored, not tracked (the `.local` file does not exist on this machine) |
| Key-pattern scan of tracked files (`sk-`, `AIza`, `ghp_`, `github_pat_`, `gsk_`, `xox*`, `AKIA`, private-key blocks, `key/secret/token/password = <16+ chars>`) | no matches |
| Same patterns over all git history | no matches |
| Tracked `node_modules`, `target`, `dist` | none |
| Clean clone from GitHub into `/tmp`, same commit | yes |
| Clean clone: `npm ci` then `npm run build` in `frontend/` | OK (`dist/` produced) |
| Clean clone: `./mvnw -q package -DskipTests` (JDK 21) | OK (`app/target/app-0.1.0-SNAPSHOT.jar`) |
| README quick-start files present (`docker-compose.yml`, `mvnw` executable, `scripts/demo-prepare.sh`, `scripts/sweep.sh`, `scripts/prove-no-hardcoding.sh`, `docs/DEMO-SCRIPT.md`, `docs/NEW-DATA.md`, `.env.example`, `frontend/package-lock.json`) | all present |

## Not covered by freeze prep

- No Postgres, API, worker or sweep was started from the clean clone; the quick-start run itself was not repeated.
- No `LICENSE` file is in the repository (listed as a TODO in the README).
- Team member names and roles remain the TODO line in the README, as written.
