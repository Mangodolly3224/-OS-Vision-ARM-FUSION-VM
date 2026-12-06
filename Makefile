.PHONY: all guest runtime host test
all: host

guest:
	$(MAKE) -C guest-os

runtime:
	python3 scripts/package-qemu.py

host: guest runtime
	./gradlew :android-host:assembleDebug

test:
	mkdir -p guest-os/build/tests
	javac -d guest-os/build/tests fusion-core/src/main/java/com/vectras/fusion/FusionPolicy.java fusion-tests/PolicyTest.java
	java -cp guest-os/build/tests PolicyTest
	javac -d guest-os/build/tests fusion-core/src/main/java/com/vectras/fusion/VmProcessStop.java fusion-tests/VmProcessStopTest.java
	java -cp guest-os/build/tests com.vectras.fusion.VmProcessStopTest
	javac -d guest-os/build/tests android-host/src/main/java/com/osvision/arm/TerminalLog.java fusion-tests/TerminalLogTest.java
	java -cp guest-os/build/tests com.osvision.arm.TerminalLogTest
	javac -d guest-os/build/tests fusion-core/src/main/java/com/vectras/fusion/SnapshotManifest.java fusion-core/src/main/java/com/vectras/fusion/QemuArgumentBuilder.java fusion-tests/SnapshotManifestTest.java
	java -cp guest-os/build/tests com.vectras.fusion.SnapshotManifestTest
