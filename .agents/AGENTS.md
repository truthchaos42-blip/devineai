# Workspace Token & Context Guardrails (traceshield)

1. **Scoped Memory Only:** Read ONLY `@C:\AI-Hub\hot\scoped\ctx_android.json` when checking project state or rules. Never load the full `memories.json` dump or query broad tags across unrelated workspaces.
2. **Strict `@file` Targeting:** Only read files explicitly referenced via `@filename` or directly required for the active build/test step. Do not scan parent directories.
3. **Zero-Pro Floor Ops:** Do NOT spend Pro tokens generating SBAR handoffs, auditing `memory.db`, or organizing files. Offload all SBAR briefs and memory writes to local Hermes (`gemma4:e2b` / `HermesBrief.exe`).
4. **Session Hygiene:** Run `/compact` immediately after multi-file exploration, keep responses concise, and use `/clear` once automated verification passes.
