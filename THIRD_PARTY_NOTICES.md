# Third-Party Notices

## Launcher Artwork

`artwork/foreground.svg` adapts the music-symbol paths from the upstream
`resources/icon.svg`. It is distributed under the repository's Apache 2.0
license. The circular background, layered composition, and rasterization
script were added for this spatial application.

`@resvg/resvg-js` 2.6.2 is a development-only SVG rasterizer, licensed under
MPL-2.0. Its source and license are available at
https://github.com/yisibl/resvg-js/tree/v2.6.2. It is not packaged in the APK.

## Lucide Icons 0.468.0

The `space_ic_*.xml` Android VectorDrawable resources are mechanical conversions
of the SVG node trees published in the official `lucide` npm package, version
0.468.0. The geometry and stroke styling are preserved; the strokes use white
as their base color for application tinting.

- Source: https://github.com/lucide-icons/lucide/tree/0.468.0
- Package: https://registry.npmjs.org/lucide/-/lucide-0.468.0.tgz
- Reproduce: `node scripts/sync-pico-icons.mjs`
- Verify: `node scripts/sync-pico-icons.mjs --check`

The generation script checks the pinned npm package SHA-512 integrity before
loading its structured SVG node exports. It does not install an application
dependency. Node.js 18 or newer and `tar` are required to regenerate resources.

### ISC License

Copyright (c) for portions of Lucide are held by Cole Bemis 2013-2022 as part of Feather (MIT). All other copyright (c) for Lucide are held by Lucide Contributors 2022.

Permission to use, copy, modify, and/or distribute this software for any
purpose with or without fee is hereby granted, provided that the above
copyright notice and this permission notice appear in all copies.

THE SOFTWARE IS PROVIDED "AS IS" AND THE AUTHOR DISCLAIMS ALL WARRANTIES
WITH REGARD TO THIS SOFTWARE INCLUDING ALL IMPLIED WARRANTIES OF
MERCHANTABILITY AND FITNESS. IN NO EVENT SHALL THE AUTHOR BE LIABLE FOR
ANY SPECIAL, DIRECT, INDIRECT, OR CONSEQUENTIAL DAMAGES OR ANY DAMAGES
WHATSOEVER RESULTING FROM LOSS OF USE, DATA OR PROFITS, WHETHER IN AN
ACTION OF CONTRACT, NEGLIGENCE OR OTHER TORTIOUS ACTION, ARISING OUT OF
OR IN CONNECTION WITH THE USE OR PERFORMANCE OF THIS SOFTWARE.
