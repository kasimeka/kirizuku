package moe.shizuku.manager.start

/** adbd answered on [port] and was gone once kirizuku stopped requesting wireless debugging. */
class AdbdLostException(port: Int) :
    Exception("adbd on port $port went away once kirizuku stopped requesting wireless debugging")
