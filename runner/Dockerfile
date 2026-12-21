FROM debian:bookworm-slim@sha256:8fc23199a66929a35c183c2592c022cd5a99f07fd512fc0e1b9cee4b7329fe2c AS base
RUN apt-get update && apt-get install -y --no-install-recommends python3 libstdc++6 \
    && rm -rf /var/lib/apt/lists/*
ENV HOME=/tmp LANG=C.UTF-8
WORKDIR /work
ENTRYPOINT ["/usr/bin/python3","-I","-B","/guard.py"]

FROM base AS native
RUN apt-get update && apt-get install -y --no-install-recommends gcc g++ libc6-dev \
    && rm -rf /var/lib/apt/lists/*

FROM base AS interpreted
RUN apt-get update && apt-get install -y --no-install-recommends pypy3 \
    && rm -rf /var/lib/apt/lists/*

FROM eclipse-temurin:21-jdk-jammy@sha256:22f88be5b263ffcbe2e2d70eeea13478a6010736146194f0bfb7f68d91d5bbf1 AS jdk
RUN jlink --add-modules java.base,java.logging,java.management,jdk.unsupported \
    --strip-debug --no-man-pages --no-header-files --output /opt/runtime

FROM base AS jvm
COPY --from=jdk /opt/runtime /opt/java
COPY guard.py /
USER 65532:65532

FROM base AS javac
COPY --from=jdk /opt/java/openjdk /opt/java
COPY Compile.java /opt/preheat/
RUN /opt/java/bin/javac -proc:none /opt/preheat/Compile.java
COPY guard.py /
USER 65532:65532

FROM native AS gcc
RUN header="$(find /usr/include -path '*/bits/stdc++.h' -print -quit)" \
    && test -n "$header" && g++ -std=c++20 -O2 -x c++-header "$header" -o "$header.gch"
COPY guard.py /
USER 65532:65532

FROM interpreted AS pypy
COPY guard.py /
USER 65532:65532

FROM base AS runtime
COPY guard.py /
USER 65532:65532
