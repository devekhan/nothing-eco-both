package app.nothingeco

import android.app.Application

class EcoApp : Application() {
    val link: Link by lazy { Link(this) }
}
