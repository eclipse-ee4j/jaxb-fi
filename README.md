[//]: # " Copyright (c) 2021, 2026 Contributors to the Eclipse Foundation. "
[//]: # " Copyright (c) 2018, 2021 Oracle and/or its affiliates. All rights reserved. "
[//]: # "  "
[//]: # " This program and the accompanying materials are made available under the "
[//]: # " terms of the Eclipse Distribution License v. 1.0, which is available at "
[//]: # " http://www.eclipse.org/org/documents/edl-v10.php. "
[//]: # "  "
[//]: # " SPDX-License-Identifier: BSD-3-Clause "

# Fast Infoset

[![Build Status](https://github.com/eclipse-ee4j/jaxb-fi/actions/workflows/maven.yml/badge.svg?branch=master)](https://github.com/eclipse-ee4j/jaxb-fi/actions/workflows/maven.yml?branch=master)

Fast Infoset is an open source implementation of the [Fast Infoset Standard](https://www.itu.int/rec/T-REC-X.891/en)
([ITU-T Rec. X.891](https://www.itu.int/rec/T-REC-X.891/en) |
[ISO/IEC 24824-1](https://www.iso.org/standard/41327.html)) for a "binary XML"
format based on the [XML Information Set](https://www.w3.org/TR/xml-infoset/).

This project is part of the [Eclipse Implementation of JAXB](https://projects.eclipse.org/projects/ee4j.jaxb-impl) project.

## Requirements

* **Running:** [JDK 11 or later](https://www.oracle.com/java/)
* **Building:** [JDK 17 or later](https://www.oracle.com/java/) and [Apache Maven 3.9.0 or later](https://maven.apache.org/download.cgi)

These minimum versions are also enforced by the `maven-enforcer-plugin` during
the build.

## Building

To build and install the artifacts locally, run in the project root:

```sh
mvn clean install
```

## License

Fast Infoset is licensed under the [Apache License, Version 2.0](LICENSE).

## Contributing

Contributions are welcome! Please review the [Contributing Guidelines](CONTRIBUTING.md).
Contributors must have signed the [Eclipse Contributor Agreement (ECA)](https://www.eclipse.org/legal/ecav1.php)
before their contributions can be accepted.

## Links

* [Javadoc](https://javadoc.io/doc/com.sun.xml.fastinfoset/FastInfoset/latest/com.sun.xml.fastinfoset/module-summary.html)
* [Mailing list](https://accounts.eclipse.org/mailing-list/jaxb-impl-dev)
* [Nightly build job](https://ci.eclipse.org/jaxb-impl/job/jaxb-fi-master-build/)
* [Slack](https://eclipsefoundationhq.slack.com/archives/C05HFLB5FTK)
* [Discussions](https://github.com/eclipse-ee4j/jaxb-ri/discussions)
