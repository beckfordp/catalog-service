// SPDX-License-Identifier: MIT

package catalogservice.domain

import java.util.Locale

/** The `q` admin search of `GET /catalogs` (gluon ADM-18): a trimmed, non-blank
  * term matched as a case-insensitive substring of `name` or `sku`. Characters
  * in the term are literal (no wildcards).
  */
final case class CatalogSearch private (term: String) {

  /** `ILIKE` pattern (backslash is Postgres's default LIKE escape): the term
    * with `\`, `%` and `_` escaped, wrapped in `%`.
    */
  def likePattern: String =
    "%" + term.flatMap {
      case c @ ('\\' | '%' | '_') => s"\\$c"
      case c                      => c.toString
    } + "%"

  /** The in-memory equivalent of the SQL match. */
  def matches(name: String, sku: String): Boolean = {
    val needle = term.toLowerCase(Locale.ROOT)
    name.toLowerCase(Locale.ROOT).contains(needle) ||
    sku.toLowerCase(Locale.ROOT).contains(needle)
  }
}

object CatalogSearch {

  val maxLength: Int = 100

  /** Client-facing message for an over-long `q`. */
  val invalidMessage: String = s"q must be at most $maxLength characters"

  /** The pattern used when there is no search: every row. */
  val matchAll: String = "%"

  /** Absent, empty or blank is no search; over `maxLength` after trimming is
    * `InvalidSearch`.
    */
  def from(
      value: Option[String]
  ): Either[InvalidSearch.type, Option[CatalogSearch]] =
    value.map(_.trim).filter(_.nonEmpty) match {
      case None                                  => Right(None)
      case Some(term) if term.length > maxLength => Left(InvalidSearch)
      case Some(term) => Right(Some(CatalogSearch(term)))
    }
}
