package com.fgogotran.util

// Inline away the whole call, including all timestamp reads and argument evaluation.
@Suppress("UNUSED_PARAMETER")
internal inline fun observeResponse(block: ResponseObserver.() -> Unit) = Unit
