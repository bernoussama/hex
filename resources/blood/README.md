`libblood_stt-x86_64.so` is [blood-stt](https://github.com/forktheseguys/blood-stt) (Apache-2.0, `LICENSE`), written in
Blood, at commit 2fb772b with `blood-stt.patch`: a C library, custom vocabulary, and a pick among a list of languages.
`src/transcription/blood.rs` embeds it. To rebuild it, in a patched blood-stt checkout (Blood 0.0.28):

    BLOOD_CPU=x86-64-v3 blood build blood_stt_c.main --emit cdylib --emit-header blood_stt.h -o libblood_stt-x86_64.so
