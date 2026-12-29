# Third-party notices

## Apple Lossless Audio Codec (ALAC)

`launcher/src/com/hometv/shell/Alac.java` is a Java port of the decoder in Apple's open-source ALAC
implementation (`ALACDecoder.cpp`, `ag_dec.c`, `dp_dec.c`), <https://github.com/macosforge/alac>.
The port is modified: it handles 16-bit audio only and reuses its buffers between frames.

Copyright (c) 2011 Apple Inc.
Licensed under the Apache License, Version 2.0. See [licenses/Apache-2.0.txt](licenses/Apache-2.0.txt).

## JetBrains Mono

`launcher/assets/console.ttf` and `docs/demo/console.woff2` are subsets of JetBrains Mono, cut
down to stay small.

Copyright 2020 The JetBrains Mono Project Authors (<https://github.com/JetBrains/JetBrainsMono>).
Licensed under the SIL Open Font License 1.1. See
[launcher/assets/font-license.txt](launcher/assets/font-license.txt).
