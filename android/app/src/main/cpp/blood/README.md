libhexears.so and blood_stt.h are blood-stt (Apache-2.0), https://github.com/forktheseguys/blood-stt, written in Blood,
with two additions: custom vocabulary (words that sound like a term are scored against it in the same audio) and a pick
among a list of languages. The NDK can't compile Blood, so the library is checked in. To rebuild it, in the patched
blood-stt checkout (Blood 0.0.28):

    BLOOD_CPU=cortex-a76 blood build blood_stt_c.main --emit cdylib --target aarch64-linux-android \
        --emit-header blood_stt.h -o arm64-v8a/libhexears.so

cortex-a76 is what gives it dot-product instructions; `runsBlood` in EngineLibrary.kt keeps it off processors without them.
