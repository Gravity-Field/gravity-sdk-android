@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package ai.gravityfield.gravity_sdk.models

import kotlinx.serialization.Serializable
import kotlinx.serialization.EncodeDefault

@Serializable
data class User(
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val uid: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val custom: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val ses: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val attributes: Map<String, String>? = null
) {
    companion object {
        fun fromJson(json: Map<String, Any?>): User {
            return User(
                uid = json["uid"] as? String,
                ses = json["ses"] as? String
            )
        }
    }
}
