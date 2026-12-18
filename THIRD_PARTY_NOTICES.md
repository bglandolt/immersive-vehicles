# Third-party notices

No third-party source code is included in this project yet. Everything was written fresh after reading the projects below.

**Recurrent Complex file format (stage 3).** `core/RcstReader` reads .rcst files, the structure format of Recurrent Complex by Lukas Tenbrink (MIT licence) and its library IvToolkit (Apache License 2.0). Our reader was written from the file layout; no Recurrent Complex or IvToolkit code is copied. Reading a file format needs no notice, but credit is fair: "Reads Recurrent Complex structure files (.rcst)."

When code is ported from them, add the notices here and keep the original file headers:

- **MovingWorld** (TridentMC/MovingWorld, 1.12 branch) by darkevilmac (Benjamin K) and contributors. Apache License 2.0. Include the licence text and state which files were changed.
- **Archimedes' Ships** by Ckathode. MIT License, Copyright (c) 2014 Ckathode. MovingWorld says large portions of its code are based on it, so keep this notice on any ported assembler, renderer or rotation code.
- **DavincisVessels** (TridentMC/DavincisVessels) is used for reference only. See AUDIT.md section 2 for why porting from it carries licence risk.
