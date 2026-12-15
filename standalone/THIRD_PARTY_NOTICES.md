# Third-party notices

## AARE

- Project: AARE — Android Auto, without Google
- Upstream: https://github.com/prototux/AARE
- Pinned source commit: 56ffb5228e74669c5a6aa51c421969c898c54571
- License: GNU General Public License v3.0 or later (GPL-3.0-or-later)
- Integrated component: `aap/` pure-JVM Android Auto Projection Protocol implementation.
- The upstream repository is included as a Git submodule at `standalone/aare`; only its `:aap` Gradle module is included in the CarAsistant Standalone build. The upstream `:app`, `:headunit` and `:xposed` modules are not Android dependencies of this app.
- Upstream copyright and license notices are preserved in the submodule. The GPL text is also included at `standalone/LICENSE`.

CarAsistant Standalone is being distributed under GPL-3.0-or-later. Modifications to AARE-derived code will be identified and retained with their corresponding notices.
