.PHONY: all guest runtime host test
all: host

guest:
	$(MAKE) -C guest-os

runtime:
	python3 scripts/package-qemu.py

host: guest runtime
	./gradlew :app:assembleDebug

test:
	mkdir -p guest-os/build/tests
	javac -d guest-os/build/tests fusion-config/src/main/java/com/vectras/fusion/FusionPolicy.java fusion-tests/PolicyTest.java
	java -cp guest-os/build/tests PolicyTest
	javac -d guest-os/build/tests fusion-display/src/main/java/com/osvision/arm/RfbPixels.java fusion-tests/RfbPixelsTest.java
	java -cp guest-os/build/tests com.osvision.arm.RfbPixelsTest
	javac -d guest-os/build/tests fusion-engine/src/main/java/com/vectras/fusion/VmProcessStop.java fusion-tests/VmProcessStopTest.java
	java -cp guest-os/build/tests com.vectras.fusion.VmProcessStopTest
	javac -d guest-os/build/tests fusion-engine/src/main/java/com/vectras/fusion/HostCpuAffinity.java fusion-tests/HostCpuAffinityTest.java
	java -cp guest-os/build/tests com.vectras.fusion.HostCpuAffinityTest

.PHONY: benchmark
benchmark:
	mkdir -p guest-os/build/tests
	javac -d guest-os/build/tests fusion-display/src/main/java/com/osvision/arm/RfbPixels.java fusion-tests/FusionRfbBenchmark.java
	java -cp guest-os/build/tests com.osvision.arm.FusionRfbBenchmark
