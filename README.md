# blockfield-tacz-bridge

Public GPL-3.0 client/shared compatibility bridge between **Blockfield** and copyleft Minecraft 1.21.1 Fabric mods:

- **TaCZ: Refabricated** (GPL-3.0)
- **TaCZ Tweaks** (GPL-3.0)
- **CameraOverhaul** (GPL-3.0-or-later)
- **ParCool** (LGPL-3.0)
- **SimpleBedrockModel** (LGPL-3.0)

## Layout

- `tacz-bridge/` — GPL-3.0 Fabric client mod (`mod id: blockfield_tacz_bridge`), containing all client mixins, animation bridges, HUD/sound/balance adapters, and `META-INF/services/` SPI implementations.
- `tacz-bridge-common/` — GPL-3.0 / LGPL-3.0 shared TaCZ & ParCool data, reducers, stamina/balance logic, and common TaCZ mixins (files carrying `SPDX-License-Identifier: LGPL-3.0-only` are derived from ParCool formulas under LGPL-3.0-only).
- `common/src/main/java/com/lunares/blockfield/common/bridge/` and `client-bridge-api/` — MIT-licensed ServiceLoader SPI interfaces (`SPDX-License-Identifier: MIT`) used to decouple this bridge from the Blockfield client mod without mixing licenses.

## License

Unless explicitly marked otherwise by an `SPDX-License-Identifier` header (MIT for the SPI interfaces, LGPL-3.0-only for ParCool-derived files), all code in this repository is licensed under the **GNU General Public License v3.0** — see [LICENSE](LICENSE).
