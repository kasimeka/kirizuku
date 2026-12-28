package moe.shizuku.manager

/** The permission this app declares, named as Android's own Manifest class names them. */
@Suppress("ClassNaming", "ClassName") // Mirrors android.Manifest's permission.
object Manifest {

    object permission {
        const val API_V23 = "moe.shizuku.manager.permission.API_V23"
    }
}
