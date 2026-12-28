package com.ai.phoneagent.automation

import org.junit.runners.model.FrameworkMethod
import org.robolectric.RobolectricTestRunner
import org.robolectric.internal.bytecode.InstrumentationConfiguration

/** Plain JUnit tests and Robolectric sandboxes share one JVM. Load both JNI boundary
 * classes in the parent because the VM permits only one loader per native library. */
class NativeRuntimeRunner(testClass: Class<*>) : RobolectricTestRunner(testClass) {
    override fun createClassLoaderConfig(method: FrameworkMethod): InstrumentationConfiguration =
        InstrumentationConfiguration.Builder(super.createClassLoaderConfig(method))
            .doNotAcquireClass(NativeAgent::class.java.name)
            .doNotAcquireClass(NativePort::class.java.name)
            .build()
}
