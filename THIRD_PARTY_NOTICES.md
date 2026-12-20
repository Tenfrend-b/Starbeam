# Third-party notices & license choices

Starbeam's own source code and documentation are licensed under **GNU GPL v3.0 or later** (`GPL-3.0-or-later`); see [LICENSE](LICENSE).  
Copyright (C) 2026 Tenfrend_b and Starbeam contributors.

## Why GPL-3.0-or-later?

Starbeam is a Paper plugin. Paper/Paper API is GPL-3.0, so a GPL-3.0-or-later plugin is unambiguously compatible with the primary platform and keeps the project in the most open copyleft ecosystem the author is comfortable with. Optional integrations are compile-time `provided` dependencies and are **not bundled** in the Starbeam jar. Their licenses are compatible with publishing Starbeam under GPL-3.0-or-later:

| Component | Relationship | License | Source / license reference |
|---|---|---|---|
| Paper API 1.20.1 | Compile-time `provided`; runtime provided by Paper server | GPL-3.0 | <https://github.com/PaperMC/Paper> · <https://github.com/PaperMC/Paper/blob/master/LICENSE.md> |
| BentoBox 2.4.0 (`world.bentobox:bentobox`) | Optional compile-time `provided`; loaded only when BentoBox is installed | EPL-2.0 | <https://github.com/BentoBoxWorld/BentoBox> · <https://github.com/BentoBoxWorld/BentoBox/blob/master/LICENSE> |
| BSkyBlock | Optional server plugin (BentoBox game mode); not linked in code | EPL-2.0 | <https://github.com/BentoBoxWorld/BSkyBlock> |
| CoreProtect 25.0 (`net.coreprotect:coreprotect`) | Optional compile-time `provided`; loaded only when CoreProtect is installed | Artistic-2.0 | <https://modrinth.com/plugin/coreprotect> · <https://github.com/PlayPro/CoreProtect> |
| JUnit Jupiter 5.12.2 | Test only (`test` scope); not distributed | EPL-2.0 | <https://github.com/junit-team/junit5> |
| Maven plugins (compiler/surefire/shade/jar/resources) | Build-time only; not distributed | Apache-2.0 (mostly) | <https://maven.apache.org/> |
| AirRide | Separate plugin by the same author; **not bundled**. Starbeam's `/starbeam viz` uses the same stable single `END_ROD` particle convention as AirRide's `SlopeService$ParticleBatch` (`count=1, offset=0, speed=0`), by the author's direction | Author's own plugin | Not included in this repository |

No third-party jar files are redistributed in this repository. The previous local `libs/` directory (BentoBox/CoreProtect jars used for an offline build) has been removed from the public tree; Maven resolves these artifacts from the repositories declared in [`starbeam-paper/pom.xml`](starbeam-paper/pom.xml):

- PaperMC: <https://repo.papermc.io/repository/maven-public/>
- BentoBoxWorld via CodeMC: <https://repo.codemc.io/repository/bentoboxworld/>
- CoreProtect (PlayPro): <https://maven.playpro.com>

If you fork and redistribute a modified Starbeam jar, you remain responsible for complying with GPL-3.0-or-later (source availability, notices) and with the licenses of any optional plugins you link against. Linking against GPL-3.0 Paper APIs is done as an optional, non-bundled server-plugin integration.

## Algorithm comparison sources (no code copied)

The space-mod comparison in [README.md](README.md) and [docs/space-mod-algorithm-audit.md](docs/space-mod-algorithm-audit.md) is a static source/architecture audit of separate open-source projects. Their source is not bundled or relicensed here. Pinned commits and file-level citations are in the audit appendix:

- Galacticraft (GTNH): <https://github.com/GTNewHorizons/Galacticraft>
- Ad Astra: <https://github.com/terrarium-earth/Ad-Astra>
- Create: Northstar Redux: <https://github.com/Astronauts-of-Create/Northstar-Redux>

Their licenses apply to their own code and are not changed by this comparison. If you copy any code from those projects, check their license first.

## Ecosystem names

BentoBox, BSkyBlock, CoreProtect, Paper, FastAsyncWorldEdit, WorldEdit, PlaceholderAPI, LuckPerms, Vault, EssentialsX, Chunky, spark, Towny, GriefPrevention, Lands, Residence, Slimefun, Oxygen System, Cosmonautics and other names are trademarks of their respective projects/authors. Starbeam only mentions them to describe optional integrations and complementary gameplay; it is not affiliated with or endorsed by them unless stated.
