# Alibaba Java formatter attribution

`java-eclipse.xml` is derived from the Alibaba P3C Eclipse formatting profile.

Copyright 1999-2017 Alibaba Group.

The upstream material is licensed under the Apache License, Version 2.0. The complete,
unmodified upstream license is included in [java-eclipse-LICENSE.txt](java-eclipse-LICENSE.txt).
This attribution applies to the derived formatter profile and does not change the license
of unrelated repository files.

## Source

- Repository: [alibaba/p3c](https://github.com/alibaba/p3c).
- Revision: `6c59c8c36ecd8722c712d5685b8c3822c1c8b030`.
- [Original formatter profile](https://github.com/alibaba/p3c/blob/6c59c8c36ecd8722c712d5685b8c3822c1c8b030/p3c-formatter/eclipse-codestyle.xml).
- [Original license](https://github.com/alibaba/p3c/blob/6c59c8c36ecd8722c712d5685b8c3822c1c8b030/license.txt).
- Original profile SHA-256: `611970f69f3d02cb930d8ffc019a3c5d280fd8af9a7e8efd98124cda7c33c8d2`.

The upstream repository root and formatter directory do not list a separate `NOTICE`
file at this revision. This file records this repository's attribution and modifications;
it is not an upstream `NOTICE` file.

## Local modifications

- Removed explanatory comments and reformatted the XML.
- Renamed the profile from `P3C-CodeStyle` to `Alibaba-Ride-Java21`.
- Added Java 21 source, compliance and target compiler settings.
- Added source, license and modification notices.

The upstream formatter rule values, including four-space indentation and the 120-column
wrapping target, are retained. Keep this attribution, the license copy and the modification
notice in `java-eclipse.xml` when redistributing the derived profile.
