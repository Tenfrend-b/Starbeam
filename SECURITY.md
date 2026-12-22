[简体中文](SECURITY.zh-CN.md) | **English**

# Security policy

Starbeam runs inside a Paper server and accepts admin commands, RCON-style operator input, region/island data from BentoBox and optional `BlockStateOracle` callbacks from other plugins. Treat it as privileged server code.

## Reporting

Please report security issues privately to the repository maintainer (open a GitHub security advisory / private issue for the repository) rather than a public issue with exploit details. Include:

- Starbeam version (`/version Starbeam` or jar filename), Paper version, BentoBox/CoreProtect versions if relevant;
- configuration (redact credentials and player data);
- reproduction steps / minimal log excerpt.

No credentials, server addresses, player IPs or world seeds belong in public issues or benchmark data.

## Scope notes

- `starbeam.admin` grants map inspection, region load/unload, oracle takeover and test commands; keep it OP-only.
- `BlockStateOracle` runs on the server main thread during event/baseline classification; a malicious or slow oracle can stall the main thread. Only install trusted plugins that register oracles.
- `tools/rcon.py` reads credentials only from `STARBEAM_RCON_*` environment variables; never commit passwords.
- Archived `.sbm`/group files are data, not executable code; they are strictly validated before install (policy/world/origin/size/digests), but treat untrusted archives as untrusted input and keep backups.
