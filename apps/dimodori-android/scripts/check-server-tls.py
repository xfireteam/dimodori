#!/usr/bin/env python3
"""Real TLS behaviour of the server probe: certificates, 308, deadline and cancellation.

Needs kotlinc, a JDK and network access to Maven Central. Not a device test.
"""
from pathlib import Path
import shutil
import subprocess
import tempfile
import urllib.request

ROOT = Path(__file__).resolve().parents[1]
NET = ROOT / "data/src/androidMain/com/jellycine/data/network"
MAVEN = "https://repo1.maven.org/maven2/"
JARS = [
    "com/squareup/okhttp3/okhttp-jvm/5.3.2/okhttp-jvm-5.3.2.jar",
    "com/squareup/okio/okio-jvm/3.16.4/okio-jvm-3.16.4.jar",
    # Supplies android.* and org.json so the production files compile unchanged.
    "org/robolectric/android-all/15-robolectric-12650502/android-all-15-robolectric-12650502.jar",
]


def main():
    kotlin_lib = Path(shutil.which("kotlinc")).resolve().parents[1] / "lib"
    java_home = Path(shutil.which("java")).resolve().parents[1]
    with tempfile.TemporaryDirectory(prefix="server-tls-") as tmp:
        tmp = Path(tmp)

        def run(*args, **kw):
            subprocess.run([str(a) for a in args], cwd=tmp, check=True, **kw)

        jars = []
        for path in JARS:
            target = tmp / Path(path).name
            urllib.request.urlretrieve(MAVEN + path, target)
            jars.append(target)

        store = ["-storepass", "changeit", "-keypass", "changeit", "-storetype", "PKCS12"]

        def keytool(*args):
            run("keytool", *args, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)

        keytool("-genkeypair", "-keystore", "ca.p12", *store, "-alias", "ca", "-keyalg", "RSA",
                "-dname", "CN=TestCA", "-ext", "bc=ca:true", "-startdate", "-900d", "-validity", "2000")
        keytool("-exportcert", "-keystore", "ca.p12", *store[:2], "-alias", "ca", "-rfc", "-file", "ca.cer")
        for name, dates in (("good", ["-validity", "300"]),
                            ("expired", ["-startdate", "-800d", "-validity", "100"])):
            keystore = f"{name}.p12"
            keytool("-genkeypair", "-keystore", keystore, *store, "-alias", "a", "-keyalg", "RSA",
                    "-dname", "CN=localhost")
            keytool("-certreq", "-keystore", keystore, *store[:2], "-alias", "a", "-file", f"{name}.csr")
            keytool("-gencert", "-keystore", "ca.p12", *store[:2], "-alias", "ca", "-infile", f"{name}.csr",
                    "-outfile", f"{name}.cer", "-rfc", "-ext", "SAN=dns:localhost", *dates)
            keytool("-importcert", "-noprompt", "-keystore", keystore, *store[:2], "-alias", "ca",
                    "-file", "ca.cer")
            keytool("-importcert", "-keystore", keystore, *store[:2], "-alias", "a", "-file", f"{name}.cer")
        shutil.copyfile(java_home / "lib/security/cacerts", tmp / "trust")
        (tmp / "trust").chmod(0o600)
        keytool("-importcert", "-noprompt", "-keystore", "trust", *store[:2], "-alias", "testca",
                "-file", "ca.cer")
        (tmp / "Stub.kt").write_text(
            'package com.jellycine.data.security\n'
            'object AuthSessionIds { fun buildServerId(u: String, i: String) = "$u|$i" }\n')

        classpath = ":".join(map(str, jars + [kotlin_lib / "kotlinx-coroutines-core-jvm.jar"]))
        sources = [NET / n for n in ("ServerConnectionManager.kt", "ServerProbe.kt",
                                     "ServerRoutePolicy.kt", "TrustedNetworks.kt")]
        run("kotlinc", *sources,
            ROOT / "data/src/commonMain/com/jellycine/data/network/ServerType.kt",
            "Stub.kt", ROOT / "scripts/ServerTlsChecks.kt", "-cp", classpath, "-d", "out")
        run("java", "-Djavax.net.ssl.trustStore=trust", "-Djavax.net.ssl.trustStorePassword=changeit",
            "-cp", f"out:{classpath}:{kotlin_lib / 'kotlin-stdlib.jar'}", "ServerTlsChecksKt", timeout=120)


if __name__ == "__main__":
    main()
