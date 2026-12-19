#!/bin/bash
cd "$(dirname "$0")"
command -v java >/dev/null || { echo "Java is not installed. Install JDK 11+"; exit 1; }
java -Dfile.encoding=UTF-8 Main.java
