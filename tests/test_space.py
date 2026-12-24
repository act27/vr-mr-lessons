"""XR-68. Column vectors, rigid transforms, metres. No XR runtime required."""

import unittest

from scripts.lessons import ROOT, documents, parse


def pose(x, y, z, turns):
    c, s = ((1, 0), (0, 1), (-1, 0), (0, -1))[turns % 4]
    return ((c, -s, 0, x), (s, c, 0, y), (0, 0, 1, z), (0, 0, 0, 1))


def mul(a, b):
    return tuple(tuple(sum(x*y for x, y in zip(row, col)) for col in zip(*b)) for row in a)


def inverse(t):
    # For rigid transforms, invert R and apply it to -translation.
    return tuple(tuple(t[j][i] for j in range(3)) +
                 (-sum(t[j][i]*t[j][3] for j in range(3)),) for i in range(3)) + ((0, 0, 0, 1),)


class AnchorTests(unittest.TestCase):
    def test_published_convention(self):
        card = next(r for r in parse(documents(ROOT)) if r.number == 68)
        self.assertIn("T(锚←物体) = inverse(T(世界←锚)) × T(世界←物体)", card.body)
        self.assertIn("T(世界←物体) = T(世界←锚) × T(锚←物体)", card.body)

    def test_translation_direction(self):
        anchor, local = pose(1, 0, 0, 0), pose(.2, 0, 0, 0)
        self.assertAlmostEqual(mul(anchor, local)[0][3], 1.2)
        self.assertAlmostEqual(mul(inverse(anchor), local)[0][3], -.8)

    def test_rotated_peer_and_round_trip(self):
        # Anchors are located independently. Their axes differ by 90 degrees.
        a, b = pose(1, 2, 3, 0), pose(-2, 3, 4, 1)
        world_a = pose(1.25, 2.5, 3.75, 1)
        local = mul(inverse(a), world_a)
        self.assertEqual(local, pose(.25, .5, .75, 1))
        world_b = mul(b, local)
        self.assertEqual(world_b, pose(-2.5, 3.25, 4.75, 2))
        self.assertNotEqual(world_b, mul(local, b))
        self.assertEqual(mul(inverse(b), world_b), local)
        self.assertEqual(mul(a, mul(inverse(b), world_b)), world_a)
