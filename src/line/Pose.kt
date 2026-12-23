package adm.line

// Where you are and where you look, as the log has told it: exact wire Doubles for position, and the look turned frame
// by frame with the game's own arithmetic, so it comes out as the exact floats the game had.
object Pose {
    var known = false
        private set
    var x = 0.0
        private set
    var y = 0.0
        private set
    var z = 0.0
        private set
    var ground = false
        private set
    var wall = false
        private set
    var yaw = Float.NaN
        private set
    var pitch = Float.NaN
        private set
    private var factor = Double.NaN
    private val posTracker = YouPosTracker()
    private val posTmp = DoubleArray(3)
    private var prevCy = 0
    private var prevCx = 0
    // seconds whose replayed look wasn't the exact angle written then, set to it
    var corrected = 0
        private set

    internal fun reset() {
        known = false
        yaw = Float.NaN
        pitch = Float.NaN
        posTracker.reset()
        prevCy = 0
        prevCx = 0
    }

    internal fun take(l: Line) {
        when (l) {
            is YouSense -> factor = l.factor
            is YouAt -> {
                posTracker.setAbs(l.x, l.y, l.z)
                x = l.x; y = l.y; z = l.z
                ground = (l.flags and 1) != 0; wall = (l.flags and 2) != 0; known = true
            }
            is YouAtg -> {
                posTracker.decode(true, l.r, posTmp)
                x = posTracker.x1; y = posTracker.y1; z = posTracker.z1
                ground = true; wall = l.r.wall != 0; known = true
            }
            is YouAta -> {
                posTracker.decode(false, l.r, posTmp)
                x = posTracker.x1; y = posTracker.y1; z = posTracker.z1
                ground = false; wall = l.r.wall != 0; known = true
            }
            is YouLook -> {
                val f = l.frames
                for (k in f.indices step 4) {
                    if (f[k + 1] == 1) {
                        yaw = Float.fromBits(f[k + 2])
                        pitch = Float.fromBits(f[k + 3])
                        prevCy = 0; prevCx = 0
                    } else {
                        prevCy = f[k + 2]; prevCx = f[k + 3]
                        yaw += (prevCy * factor).toFloat() * 0.15f
                        pitch = (pitch + (prevCx * factor).toFloat() * 0.15f).coerceIn(-90f, 90f)
                    }
                }
            }
            is YouLookd -> {
                val f = l.frames
                for (k in f.indices step 4) {
                    if (f[k + 1] == 1) {
                        yaw = Float.fromBits(f[k + 2])
                        pitch = Float.fromBits(f[k + 3])
                        prevCy = 0; prevCx = 0
                    } else {
                        val cy = prevCy + f[k + 2]
                        val cx = prevCx + f[k + 3]
                        prevCy = cy; prevCx = cx
                        yaw += (cy * factor).toFloat() * 0.15f
                        pitch = (pitch + (cx * factor).toFloat() * 0.15f).coerceIn(-90f, 90f)
                    }
                }
            }
            is YouAngle -> if (yaw != l.yaw || pitch != l.pitch) { corrected++; yaw = l.yaw; pitch = l.pitch }
            else -> {}
        }
    }
}
