// lifecycle-viewmodel 2.8.7 (Google Maven only): the factory DSL MainActivity uses.
package androidx.lifecycle.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import kotlin.reflect.KClass

abstract class CreationExtras

class InitializerViewModelFactoryBuilder {
    fun <T : ViewModel> addInitializer(clazz: KClass<T>, initializer: CreationExtras.() -> T) {}
    fun build(): ViewModelProvider.Factory = TODO()
}

inline fun <reified VM : ViewModel> InitializerViewModelFactoryBuilder.initializer(noinline initializer: CreationExtras.() -> VM) {
    addInitializer(VM::class, initializer)
}

inline fun viewModelFactory(builder: InitializerViewModelFactoryBuilder.() -> Unit): ViewModelProvider.Factory =
    InitializerViewModelFactoryBuilder().apply(builder).build()
