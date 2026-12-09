// SPDX-License-Identifier: MIT

package catalogservice.domain

/** Whether a product is on sale (gluon ADM-15). Retired products leave the
  * storefront list but stay readable by id, so orders and carts keep resolving
  * their SKUs. `wire` is the JSON / query / column value.
  */
enum CatalogStatus(val wire: String) {
  case Active extends CatalogStatus("active")
  case Retired extends CatalogStatus("retired")
}

object CatalogStatus {

  /** The status whose wire value is exactly `value`. */
  def parse(value: String): Option[CatalogStatus] =
    values.find(_.wire == value)
}

/** The `status` query filter of `GET /catalogs`: one status, or all. */
enum CatalogStatusFilter {
  case Only(status: CatalogStatus)
  case All

  /** The query value; also part of the list cache key. */
  def wire: String = this match {
    case Only(status) => status.wire
    case All          => "all"
  }
}

object CatalogStatusFilter {

  /** Client-facing message for an unknown `status` query value. */
  val invalidMessage: String =
    s"status must be one of ${(CatalogStatus.values.map(_.wire) :+ "all").mkString(", ")}"

  /** The storefront's view: active products only. */
  val default: CatalogStatusFilter = Only(CatalogStatus.Active)

  /** Absent is `default`; otherwise `active`, `retired` or `all`. */
  def from(
      value: Option[String]
  ): Either[InvalidStatusFilter.type, CatalogStatusFilter] =
    value match {
      case None        => Right(default)
      case Some("all") => Right(All)
      case Some(v)     =>
        CatalogStatus.parse(v).map(Only(_)).toRight(InvalidStatusFilter)
    }
}
