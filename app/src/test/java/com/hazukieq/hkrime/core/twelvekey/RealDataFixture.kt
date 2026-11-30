package com.hazukieq.hkrime.core.twelvekey

import java.io.File

/** Private frozen device data; reading tests never deploy, sync, or generate a corpus. */
internal object RealDataFixture {
    private val root = File(System.getenv("HKRIME_FIXTURE") ?: File(
        System.getenv("XDG_DATA_HOME") ?: File(System.getProperty("user.home"), ".local/share").path,
        "hkrime-test-data/current",
    ).path)

    private fun path(env: String, relative: String, legacy: String): File =
        System.getenv(env)?.let(::File) ?: File(root, relative).takeIf { it.exists() } ?: File(legacy)

    val data get() = path("HKRIME_REAL_DATA", "data", "/tmp/hkrime-real-data")
    val corpus get() = path("HKRIME_CORPUS", "corpus/dictionary.jsonl", "/tmp/hkrime-corpus.jsonl")
    val userCorpus get() = path("HKRIME_CORPUS_USERDB", "corpus/userdb.jsonl", "/tmp/hkrime-corpus-userdb.jsonl")
    val engine get() = path("HKRIME_HOST_SOURCE", "engine", "/tmp/hkrime-host-run/user")
}
