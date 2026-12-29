package io.github.spicyfood2.framepick.analysis

/** Pure-Kotlin validator for photo picker / document picker selection counts. */
object SelectionValidator {

    sealed class Outcome<out T> {
        data object Canceled : Outcome<Nothing>()
        data class WrongCount(val actualCount: Int) : Outcome<Nothing>()
        data class ValidPair<T>(val first: T, val second: T) : Outcome<T>()
    }

    fun <T> validate(items: List<T>): Outcome<T> = when (items.size) {
        0 -> Outcome.Canceled
        2 -> Outcome.ValidPair(items[0], items[1])
        else -> Outcome.WrongCount(items.size)
    }
}
