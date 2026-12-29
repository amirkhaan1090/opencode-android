package ir.opencodeapp.api

object Res {
    fun text(name: String): String =
        (Res::class.java.classLoader!!.getResourceAsStream("oc/$name") ?: error("missing test resource oc/$name")).bufferedReader().readText()
}
