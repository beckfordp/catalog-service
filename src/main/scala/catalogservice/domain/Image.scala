// SPDX-License-Identifier: MIT

package catalogservice.domain

/** A product image reference, parsed by `CatalogRules.image`: an absolute https
  * URL plus its non-blank alt text. Modelled as one value so alt text can never
  * exist without a URL.
  */
final case class Image(url: String, alt: String)
