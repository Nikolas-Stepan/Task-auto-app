package app.spillway.core.model

import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime

private abstract class StringSerializer<T>(name: String, val enc: (T) -> String, val dec: (String) -> T) : KSerializer<T> {
    override val descriptor = PrimitiveSerialDescriptor(name, PrimitiveKind.STRING)
    override fun serialize(encoder: Encoder, value: T) = encoder.encodeString(enc(value))
    override fun deserialize(decoder: Decoder): T = dec(decoder.decodeString())
}

object InstantSerializer : KSerializer<Instant> by object : StringSerializer<Instant>("Instant", { it.toString() }, Instant::parse) {}
object LocalDateSerializer : KSerializer<LocalDate> by object : StringSerializer<LocalDate>("LocalDate", { it.toString() }, LocalDate::parse) {}
object LocalTimeSerializer : KSerializer<LocalTime> by object : StringSerializer<LocalTime>("LocalTime", { it.toString() }, LocalTime::parse) {}
object DurationSerializer : KSerializer<Duration> by object : StringSerializer<Duration>("Duration", { it.toString() }, Duration::parse) {}
