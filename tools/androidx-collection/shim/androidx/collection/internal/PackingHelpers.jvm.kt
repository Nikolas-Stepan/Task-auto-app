package androidx.collection.internal
// Local shim: the upstream JVM actual was not located; this is the documented behaviour.
@PublishedApi internal actual fun floatFromBits(bits: Int): Float = java.lang.Float.intBitsToFloat(bits)
