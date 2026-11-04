# W08-H native-hook review bundle v3

This is a frozen **experimental review/reconstruction package** for the accepted W08-G snapshot16 Java-source changes. The support profile is a tested-input allowlist, not upstream ABI stability or production provider acceptance.

The generated `build/w08-probe/native-review-v3/` contains one canonical patch with seven changed upstream files **and all five additions** (four native Java sources plus the experiment marker), a standalone Python reconstruction tool, the G build init script, dependency-content verifier, generated lockfiles,492-entry resolved-input inventory, observer source, upstream API MIT/proxy GPL license texts, support profile and payload digest manifest. Upstream file notices and new-source headers remain in the reconstructed files. No compiled proxy, user reference JAR, credentials, workstation paths or network defaults are included in the ZIP payload. Initial v1/v2 candidates are retained: both initially built without G's `--write-locks`, selected different duplicate license/Configurate service resources, and failed the unchanged G digest. Moving from eager to original-boundary dependency checks alone did not fix the difference. Matching G's lock-writing mode reproduced G exactly; input contents and resulting locks are still checked, rather than trusting refreshed locks alone.

From `LASVCPlugin/`, using Python3 and the tested JDK25:

```powershell
python tools/w08-probe/native_bundle.py export
python tools/w08-probe/native_bundle.py verify
python tools/w08-probe/native_bundle.py build --java-home "$env:JAVA_HOME"
python tools/w08-probe/native_bundle.py runtime --java-home "$env:JAVA_HOME" --artifact build/w08-probe/native-source-snapshot16/velocity-W08-G-SOURCE-THROWAWAY.jar
```

Export requires the previously accepted G files/artifacts to match the reviewed profile. It refuses to overwrite v3. The exported manifest digest must then be recorded in the separately reviewed local `review-bundle-anchor.json`; export never silently updates that trust anchor. Reconstruction needs a clean exact baseline checkout already fetched under `build/w08-probe/velocity-source-snapshot16/` and an existing resolved Gradle cache for the offline build. It clones only into a new generated directory, applies the frozen patch using Git's index-aware canonical conversion, copies locks, verifies all twelve changed/added source files and shared-library bytes, and builds through the bundled init scripts with `--offline --write-locks --rerun-tasks`, matching G's mode. All seven resulting lockfile bytes must still equal the frozen inputs. Git index changes occur only in this disposable clone. There is no commit, branch switch, upstream submission or main-repository staging.

The standalone tool in an unpacked ZIP does not import the workspace runners or source-rewrite generators. Supply an externally reviewed manifest digest (not one freshly trusted from the same downloaded bundle), an existing clean baseline and an existing generated-output parent:

```powershell
python build/w08-probe/native-review-v3/tools/native_bundle.py build --baseline build/w08-probe/velocity-source-snapshot16 --work-base build/w08-probe --java-home "$env:JAVA_HOME" --manifest-sha256 "$reviewedManifest"
```

This rebuilds both proxy and observer from sources, checking their exact G digests and the public native API signatures. It does not launch a proxy. A separate opt-in runtime fixture may load the recorded independent reconstruction using `run.py --native-review-build` together with the G/native lifecycle flags.

The reconstructed build does **not** execute `prepare_native_source.py`/`prepare_native_hook.py` source-rewrite logic. The review patch is the only native edit input. The original G manifest hashes identify the reference result; a final archive digest/marker/public-signature check requires the exact accepted experimental G proxy. Source version/tree/cleanliness, patch surface, bundle payload, native resource and selected project dependency contents are verified. The dependency verifier checks each recorded configuration at its original resolution boundary, before its consumer, rather than eagerly resolving unrelated configurations. Final coverage compares every coordinate/file/content hash, including the changing Brigadier snapshot. Version locks alone are insufficient; original Shadow duplicate-resource precedence is preserved, not repaired by this package.

## Trust and compatibility boundaries

- `review-bundle-anchor.json` pins the entire manifest independently of the payload; `review-support.json` defines the local reviewed input profile. A rewritten payload plus self-consistent rewritten manifest is rejected against that external anchor. These hashes are **not cryptographic signing or proof of a third-party author's identity**. A party able to rewrite the trusted tool/anchor can redefine these checks.
- The input checker covers project compile/runtime/annotation-processor/test-runtime configurations. Gradle/plugin/build-logic bootstrapping executes before it and is not completely content-pinned or sandboxed. Offline mode uses pre-resolved cache; this bundle does not archive the whole build supply chain or freeze native library sources.
- Only the fixed source commit/tree, exact accepted G output JAR and recorded external bytes are in scope. Public signature checks are additive contract diagnostics; the exact artifact allowlist remains decisive. Unmodified official Velocity, stable22/other revisions, changed experimental sources/dependencies or unknown payload entries are rejected; there is no close-only/name-based fallback.
- G's original LimboAPI013034d and Rememberme1.1 hashes identify tested reference plugins. This check verifies input identity, not arbitrary third-party plugin behavior or production configuration. Other plugins and Paper/native client/version combinations remain unvalidated.
- Java/native module source compilation does not rebuild the bundled native shared libraries. Windows Java-fallback evidence and four Linux-only test skips remain explicit. Registration integrity/local completion is not identity linking, service authentication, durable/remote event receipt or gameplay admission.
- v3 does not install or launch a provider, define a stable upstream SPI, accept retry-window R02/R03, alter LASLOG schemas/permissions, or change production/SSO. Remaining security/compatibility/lifecycle gates in W08-G still apply. A failed check refuses reconstruction/build validation rather than silently upgrading/substituting inputs.

Use a new review version when changing the patch/support profile. Review the actual patch and notices alongside the tested matrices; do not advertise this package as a supported Velocity release.
