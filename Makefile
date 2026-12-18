# Builds the UCI engine as one executable file for OpenBench and other Unix-like hosts:
#   make EXE=<name> [EVALFILE=<network>] [JAVA_HOME=<jdk>]
# The file is a POSIX shell header followed by the engine jar, which the header runs as its own
# class path. The java it runs is the one from JAVA_HOME at build time, or the one on the PATH.
# Building and running need JDK 25 or later. EVALFILE replaces nets/default.nnue in the jar.

EXE ?= capstone-chess
EVALFILE ?= nets/default.nnue
BUILD := out/make

ifdef JAVA_HOME
JDK_BIN := $(JAVA_HOME)/bin/
endif
JAVAC ?= $(JDK_BIN)javac
JAR ?= $(JDK_BIN)jar
JAVA ?= $(JDK_BIN)java

.PHONY: all clean

all:
	rm -rf $(BUILD)
	mkdir -p $(BUILD)/classes/nets $(BUILD)/classes/META-INF
	"$(JAVAC)" --release 25 --add-modules jdk.incubator.vector -nowarn -sourcepath src -d $(BUILD)/classes src/engine/uci/UciEngine.java
	cp "$(EVALFILE)" $(BUILD)/classes/nets/default.nnue
	cp LICENSE NOTICE $(BUILD)/classes/META-INF/
	"$(JAR)" --create --file $(BUILD)/engine.jar --main-class engine.uci.UciEngine -C $(BUILD)/classes .
	printf '#!/bin/sh\nexec "%s" --add-modules jdk.incubator.vector -XX:MaxRAMPercentage=75 -cp "$$0" engine.uci.UciEngine "$$@"\n' "$(JAVA)" > "$(EXE)"
	cat $(BUILD)/engine.jar >> "$(EXE)"
	chmod +x "$(EXE)"

clean:
	rm -rf $(BUILD) "$(EXE)"
