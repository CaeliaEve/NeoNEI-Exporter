# NeoNEI Exporter

Client mod for GT New Horizons 2.9.x (Minecraft 1.7.10). It exports NeoNEI's Dumb Dump v1 format from a running client.

Build on JDK 25 in PowerShell:

```powershell
.\gradlew.bat forgeDevJar reobfJar test
```

Copy `build/libs/neonei_exporter-0.1.0.jar` to the GTNH instance's `mods/` folder. Launch the game, join a world, and wait for NEI's item list to load. Use `/neonei status`, `/neonei cancel`, or `/neonei export <mode>`:

| Mode | Exports |
| --- | --- |
| `data` | Items, fluids, ore dictionary, NEI groups, categories, recipes, GT domains, and current locale text |
| `icons` | 64×64 item and fluid PNGs in `icons.tar` |
| `locale` | Current locale item, fluid, and category text without loading recipe contents |
| `all` | Data and icons |

Dumps land in `neonei-exporter/dumps/<job-id>/` under the game directory. A finished dump has `manifest.json`. Inspect `diagnostics.jsonl` for skipped rows and mod callback failures. Some NEI handlers only expose recipes for a specific lookup and cannot list their full catalog.

The running client writes `neonei-exporter/connection.json` with the local port and token. Send `Authorization: Bearer <token>` to `http://127.0.0.1:<port>`:

| Endpoint | Action |
| --- | --- |
| `GET /status` | Read client readiness and the current or latest job |
| `GET /handlers` | List category IDs, handler classes, adapters, and names |
| `POST /export` | Start a job with JSON such as `{"mode":"data","handlers":["gt.recipe.assembler"]}`. Omit `handlers` to include every handler. |
| `GET /job?id=<job-id>` | Poll a job. Omit `id` for the current or latest job. |
| `POST /cancel` | Cancel the running job |
