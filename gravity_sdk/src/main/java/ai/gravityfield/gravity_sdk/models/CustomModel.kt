package ai.gravityfield.gravity_sdk.models

data class CustomModel(
    val json: String?,
) {
    /** `json` arrived with a wrong type, which leaves [json] null too. */
    internal var damaged = false
        private set

    companion object {
        @Suppress("UNCHECKED_CAST")
        fun fromJson(json: Map<String, Any?>): CustomModel {
            return CustomModel(
                json = json["json"] as? String,
            ).also { it.damaged = json["json"] != null && it.json == null }
        }
    }
}
