package moe.shizuku.manager

/** The permission and group this app declares, named as Android's own Manifest class names them. */
@Suppress("ClassNaming", "ClassName") // Mirrors android.Manifest's permission and permission_group.
object Manifest {

    object permission_group {
        const val API = "moe.shizuku.manager.permission-group.API"
    }

    object permission {
        const val API_V23 = "moe.shizuku.manager.permission.API_V23"
    }
}
