// SPDX-License-Identifier: MIT

package catalogservice.domain

/** A catalog entry as stored. `longDescription` feeds the storefront product
  * overlay; `image` is the optional product picture; `status` says whether it
  * is still on sale.
  */
final case class Catalog(
    id: CatalogId,
    name: String,
    description: String,
    priceCents: Int,
    sku: String,
    longDescription: Option[String],
    image: Option[Image],
    status: CatalogStatus,
    createdAt: java.time.Instant,
    updatedAt: java.time.Instant
)
