// SPDX-License-Identifier: MIT

package catalogservice.domain

/** A catalog entry as stored. `longDescription` feeds the storefront product
  * overlay; `image` is the optional product picture.
  */
final case class Catalog(
    id: CatalogId,
    name: String,
    description: String,
    priceCents: Int,
    sku: String,
    longDescription: Option[String],
    image: Option[Image],
    createdAt: java.time.Instant,
    updatedAt: java.time.Instant
)
