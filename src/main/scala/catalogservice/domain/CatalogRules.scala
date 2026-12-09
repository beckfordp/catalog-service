// SPDX-License-Identifier: MIT

package catalogservice.domain

import cats.syntax.either._
import cats.syntax.traverse._

/** The mutable fields of a catalog entry, parsed by `CatalogRules.details`. */
final case class CatalogDetails(
    name: String,
    description: String,
    priceCents: Int,
    longDescription: Option[String],
    image: Option[Image]
)

/** A new catalog entry, parsed by `CatalogRules.newCatalog`. */
final case class NewCatalog(details: CatalogDetails, sku: String)

/** Field rules for create/update bodies, defined once: a non-blank name and
  * SKU, a price of at least 0 cents, a valid optional image (see `image`).
  * `description` and `longDescription` may be empty; `longDescription` is
  * uncapped.
  */
object CatalogRules {

  /** Client-facing message for a blank `name`; shared with the REST docs
    * example so the two can't drift.
    */
  val blankNameMessage: String = "name must not be blank"

  /** Client-facing message for a negative `priceCents`; shared with the REST
    * docs example so the two can't drift.
    */
  def negativePriceMessage(priceCents: Int): String =
    s"priceCents must be at least 0, got $priceCents"

  /** Client-facing message for a blank `sku`; shared with the REST docs example
    * so the two can't drift.
    */
  val blankSkuMessage: String = "sku must not be blank"

  /** Longest accepted `imageUrl`, in characters. */
  val maxImageUrlLength: Int = 2048

  /** Longest accepted `imageAlt`, in characters. */
  val maxImageAltLength: Int = 300

  /** Client-facing message for `imageAlt` sent without `imageUrl`. */
  val imageAltWithoutUrlMessage: String = "imageAlt requires imageUrl"

  /** Client-facing message for an `imageUrl` that isn't absolute https. */
  val imageUrlNotHttpsMessage: String = "imageUrl must be an absolute https URL"

  /** Client-facing message for an over-long `imageUrl`. */
  def imageUrlTooLongMessage(length: Int): String =
    s"imageUrl must be at most $maxImageUrlLength characters, got $length"

  /** Client-facing message for a missing or blank `imageAlt` with a URL. */
  val blankImageAltMessage: String =
    "imageAlt must not be blank when imageUrl is set"

  /** Client-facing message for an over-long `imageAlt`. */
  def imageAltTooLongMessage(length: Int): String =
    s"imageAlt must be at most $maxImageAltLength characters, got $length"

  /** Client-facing message for an unknown `status` on update. */
  val invalidStatusMessage: String =
    s"status must be one of ${CatalogStatus.values.map(_.wire).mkString(", ")}"

  /** Parses the optional update `status`: absent means leave it unchanged. */
  def status(
      value: Option[String]
  ): Either[InvalidCatalog, Option[CatalogStatus]] =
    value.traverse(v =>
      CatalogStatus.parse(v).toRight(InvalidCatalog(invalidStatusMessage))
    )

  /** Parses the optional image fields: both absent is no image; a URL must be
    * absolute https with a host and at most 2048 characters, and needs
    * non-blank alt text of at most 300 characters; alt text alone is rejected.
    */
  def image(
      imageUrl: Option[String],
      imageAlt: Option[String]
  ): Either[InvalidCatalog, Option[Image]] =
    (imageUrl, imageAlt) match {
      case (None, None)     => Right(None)
      case (None, Some(_))  => Left(InvalidCatalog(imageAltWithoutUrlMessage))
      case (Some(url), alt) =>
        for {
          u <- imageUrlRule(url)
          a <- imageAltRule(alt)
        } yield Some(Image(u, a))
    }

  private def imageUrlRule(url: String): Either[InvalidCatalog, String] =
    if (url.length > maxImageUrlLength)
      Left(InvalidCatalog(imageUrlTooLongMessage(url.length)))
    else if (isAbsoluteHttps(url)) Right(url)
    else Left(InvalidCatalog(imageUrlNotHttpsMessage))

  private def isAbsoluteHttps(url: String): Boolean =
    Either
      .catchOnly[java.net.URISyntaxException](new java.net.URI(url))
      .toOption
      .exists(u =>
        u.isAbsolute && "https".equalsIgnoreCase(u.getScheme) &&
          Option(u.getHost).exists(_.nonEmpty)
      )

  private def imageAltRule(
      alt: Option[String]
  ): Either[InvalidCatalog, String] =
    alt.filterNot(_.isBlank) match {
      case None => Left(InvalidCatalog(blankImageAltMessage))
      case Some(a) if a.length > maxImageAltLength =>
        Left(InvalidCatalog(imageAltTooLongMessage(a.length)))
      case Some(a) => Right(a)
    }

  def details(
      name: String,
      description: String,
      priceCents: Int,
      longDescription: Option[String],
      imageUrl: Option[String],
      imageAlt: Option[String]
  ): Either[InvalidCatalog, CatalogDetails] =
    if (name.isBlank) Left(InvalidCatalog(blankNameMessage))
    else if (priceCents < 0)
      Left(InvalidCatalog(negativePriceMessage(priceCents)))
    else
      image(imageUrl, imageAlt).map(
        CatalogDetails(name, description, priceCents, longDescription, _)
      )

  def newCatalog(
      name: String,
      description: String,
      priceCents: Int,
      sku: String,
      longDescription: Option[String],
      imageUrl: Option[String],
      imageAlt: Option[String]
  ): Either[InvalidCatalog, NewCatalog] =
    details(name, description, priceCents, longDescription, imageUrl, imageAlt)
      .flatMap { d =>
        Either.cond(
          !sku.isBlank,
          NewCatalog(d, sku),
          InvalidCatalog(blankSkuMessage)
        )
      }
}
