package io.fintech.patterns.idempotency.service

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ArrayNode
import com.fasterxml.jackson.databind.node.ObjectNode
import org.springframework.stereotype.Component
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/**
 * Produces deterministic SHA-256 request fingerprints insensitive to JSON field ordering or whitespace.
 *
 * Hashing `METHOD + PATH + canonicalJson(payload)` ensures reusing an `Idempotency-Key` with a
 * modified amount, currency, destination, or endpoint is immediately rejected with `422`.
 */
@Component
class RequestFingerprintService(
    private val objectMapper: ObjectMapper,
) {
    fun fingerprint(httpMethod: String, path: String, payload: Any): String {
        val tree = objectMapper.valueToTree<JsonNode>(payload)
        val canonicalJson = objectMapper.writeValueAsString(canonicalize(tree))
        val material = "${httpMethod.uppercase()}\n${path.trim()}\n$canonicalJson"
        return sha256Hex(material)
    }

    private fun canonicalize(node: JsonNode): JsonNode =
        when (node) {
            is ObjectNode -> {
                val sorted = objectMapper.createObjectNode()
                val sortedFieldNames = buildList {
                    node.fieldNames().forEachRemaining { add(it) }
                }.sorted()
                for (name in sortedFieldNames) {
                    sorted.set<JsonNode>(name, canonicalize(node.get(name)))
                }
                sorted
            }
            is ArrayNode -> {
                val arr = objectMapper.createArrayNode()
                node.forEach { arr.add(canonicalize(it)) }
                arr
            }
            else -> node
        }

    private fun sha256Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(input.toByteArray(StandardCharsets.UTF_8))
        return digest.joinToString(separator = "") { "%02x".format(it) }
    }
}
