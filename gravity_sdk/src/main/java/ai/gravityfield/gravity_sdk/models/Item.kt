package ai.gravityfield.gravity_sdk.models

data class Item(
    val id: String,
    val values: Map<String, String>,
) {
    companion object {
        fun fromJson(json: Map<String, Any?>): Item {
            return Item(
                id = json["id"] as String,
                values = json["values"]?.let { raw ->
                    if (raw is List<*> && raw.isEmpty()) emptyMap() else {
                        require(raw is Map<*, *>) { "Malformed item values" }
                        raw.entries.associate { (key, value) ->
                            (key as String) to (value as String)
                        }
                    }
                } ?: emptyMap()
            )
        }
    }
}
