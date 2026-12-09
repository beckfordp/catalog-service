// SPDX-License-Identifier: MIT

package catalogservice

import catalogservice.domain.{CatalogDetails, Image}

/** Test helpers for building store inputs. */
object CatalogFixtures {

  /** Card-only details: no long description, no image. */
  def details(
      name: String,
      description: String,
      priceCents: Int
  ): CatalogDetails = CatalogDetails(name, description, priceCents, None, None)

  /** Details with overlay copy and an image, for round-trip tests. */
  val withCopyAndImage: CatalogDetails = CatalogDetails(
    "Widget",
    "A very fine widget",
    1999,
    Some("A long paragraph about the widget."),
    Some(Image("https://images.unsplash.com/photo-1?w=800", "A widget"))
  )
}
