package work.lclpnet.gaco.assetv2.config

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
sealed interface RepositoryAuth {

    @Serializable
    @SerialName("header")
    data class Header(
        val header: String = "Authorization",
        val value: String,
    ) : RepositoryAuth {
        override fun toString(): String = "Header(header=$header, value=***)"
    }

    @Serializable
    @SerialName("basic")
    data class Basic(
        val user: String,
        val password: String,
    ) : RepositoryAuth {
        override fun toString(): String = "Basic(user=$user, password=***)"
    }
}
