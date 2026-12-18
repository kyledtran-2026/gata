import unittest

from gata_in.output import seconds, table


class TableTest(unittest.TestCase):

    def test_numbers_right_text_left_none_empty(self):
        text = table(["Step", "Queued", "Worker"],
                     [["300 describe_images", 2, "w1"],
                      ["600 questions", 12, None]])
        self.assertEqual(
            "Step                Queued Worker\n"
            "----                ------ ------\n"
            "300 describe_images      2 w1\n"
            "600 questions           12",
            text)

    def test_mixed_column_is_left_aligned(self):
        text = table(["A"], [[1], ["x"]])
        self.assertEqual("A\n-\n1\nx", text)


class SecondsTest(unittest.TestCase):

    def test_formats(self):
        self.assertEqual("0m59s", seconds(59))
        self.assertEqual("1h02m", seconds(3725))
        self.assertEqual("-0m30s", seconds(-30))
        self.assertEqual("", seconds(None))


if __name__ == "__main__":
    unittest.main()
