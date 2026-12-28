package androidx.activity.result

import androidx.activity.result.contract.ActivityResultContract

abstract class ActivityResultLauncher<I> {
    open fun launch(input: I) = launch(input, null)
    abstract fun launch(input: I, options: androidx.core.app.ActivityOptionsCompat?)
    abstract fun unregister()
    abstract val contract: ActivityResultContract<I, *>
}

fun ActivityResultLauncher<Unit>.launch(options: androidx.core.app.ActivityOptionsCompat? = null) {}

class ActivityResult(val resultCode: Int, val data: android.content.Intent?)

class IntentSenderRequest private constructor() {
    class Builder(intentSender: android.content.IntentSender) {
        fun setFillInIntent(fillInIntent: android.content.Intent?): Builder = this
        fun setFlags(values: Int, mask: Int): Builder = this
        fun build(): IntentSenderRequest = TODO()
    }
}
