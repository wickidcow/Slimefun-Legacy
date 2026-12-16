"""Check Spotless line wrapping without accepting different Java expressions."""

import unittest

if __package__:
    from .java_layout import unwrap_java
else:
    from java_layout import unwrap_java


class JavaLayoutTest(unittest.TestCase):
    def test_chains_and_arguments(self):
        wrapped = "callbacks\n    .get(\r\n        uuid)\n    .add(callback);"
        self.assertEqual(unwrap_java(wrapped), "callbacks.get(uuid).add(callback);")

    def test_assignment_and_condition(self):
        self.assertEqual(unwrap_java("ItemStack rest =\n  insert();"), "ItemStack rest = insert();")
        self.assertEqual(unwrap_java("first\n    && second"), "first && second")

    def test_preserves_token_boundaries_and_argument_order(self):
        self.assertNotEqual(unwrap_java("some\n    thing"), "something")
        self.assertNotEqual(unwrap_java("save(\n    b, a)"), "save(a, b)")
        self.assertEqual(unwrap_java('message("a  b")'), 'message("a  b")')


if __name__ == "__main__":
    unittest.main(argv=["test_java_layout.py"])  # verify_legacy supplies a repository path.
