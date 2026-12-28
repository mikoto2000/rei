#!/bin/sh
set -eu

SCRIPT_DIR=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)

if [ -n "${JAVA_HOME:-}" ]; then
    JAVA="$JAVA_HOME/bin/java"
else
    JAVA=java
fi

JAR="$SCRIPT_DIR/target/rei-0.0.1-SNAPSHOT.jar"
if [ ! -r "$JAR" ]; then
    echo "Rei application JAR is missing or unreadable. Install Rei or build it with ./mvnw package." >&2
    exit 1
fi

exec "$JAVA" \
    --enable-native-access=ALL-UNNAMED \
    "-Djava.net.preferIPv4Stack=true" \
    "-Djava.awt.headless=false" \
    "-Drei.computer-use.diagnostics.enabled=true" \
    -jar "$JAR" "$@"
