package liveplugin.implementation

import liveplugin.reflection.JavaClass
import org.junit.Test

import static groovy.test.GroovyAssert.shouldFail
import static liveplugin.implementation.Misc.accessField
import static liveplugin.implementation.Misc.setField

class MiscTest {
	@Test void "access to private fields"() {
		def o = new AClass()

		assert accessField(o, "i") == 123
		assert accessField(o, "i", Integer) == 123
		shouldFail(IllegalStateException) { accessField(o, "i", String) }
		shouldFail(IllegalStateException) { accessField(o, "j") }

		assert accessField(o, ["i"]) == 123
		assert accessField(o, ["a", "b", "i"]) == 123
		assert accessField(o, ["a", "b", "i"], Integer) == 123
		shouldFail(IllegalStateException) { accessField(o, ["a", "b", "i"], String) }
		shouldFail(IllegalStateException) { accessField(o, ["a", "b"]) }
	}

	@Test void "set private fields"() {
		def o = new JavaClass()

		setField(o, "i1", 10)
		setField(o, "i2", 20)
		setField(o, "i3", null)

		assert accessField(o, "i1") == 10
		assert accessField(o, "i2") == 20
		assert accessField(o, "i3") == null
	}

	@Test void "set private fields with wrong name or type"() {
		shouldFail(IllegalStateException) { setField(new JavaClass(), "wrongName", 1) }
		shouldFail(IllegalArgumentException) { setField(new JavaClass(), "i3", "foo") }
		shouldFail(IllegalArgumentException) { setField(new JavaClass(), "i2", null) }
	}

	private static class AClass {
		@SuppressWarnings("GroovyUnusedDeclaration")
		private final Integer i = 123
	}
}
