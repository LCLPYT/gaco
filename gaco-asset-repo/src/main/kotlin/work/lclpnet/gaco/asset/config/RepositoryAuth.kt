package work.lclpnet.gaco.asset.config

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
public sealed interface RepositoryAuth {

    @Serializable
    @SerialName("header")
    public data class Header(
        val header: String = "Authorization",
        val value: String,
    ) : RepositoryAuth {
        override fun toString(): String = "Header(header=$header, value=***)"
    }

    @Serializable
    @SerialName("basic")
    public data class Basic(
        val user: String,
        val password: String,
    ) : RepositoryAuth {
        override fun toString(): String = "Basic(user=$user, password=***)"
    }
}
