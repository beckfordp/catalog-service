// SPDX-License-Identifier: MIT

package catalogservice.domain

import munit.FunSuite

/** gluon ADM-18: the `q` admin search term. */
class CatalogSearchSuite extends FunSuite {

  test("absent, empty and blank mean no search") {
    List(None, Some(""), Some("   ")).foreach(v =>
      assertEquals(CatalogSearch.from(v), Right(None), v)
    )
  }

  test("a term is trimmed") {
    assertEquals(
      CatalogSearch.from(Some("  Submariner ")).map(_.map(_.term)),
      Right(Some("Submariner"))
    )
  }

  test("100 characters after trimming is allowed; 101 is rejected") {
    assert(CatalogSearch.from(Some(" " + "a" * 100 + " ")).isRight)
    assertEquals(CatalogSearch.from(Some("a" * 101)), Left(InvalidSearch))
    assertEquals(
      CatalogSearch.invalidMessage,
      "q must be at most 100 characters"
    )
  }

  test("pattern is a case-insensitive substring with % _ \\ literal") {
    def pattern(q: String) =
      CatalogSearch.from(Some(q)).toOption.flatten.map(_.likePattern)
    assertEquals(pattern("sub"), Some("%sub%"))
    assertEquals(pattern("50%_off\\x"), Some("%50\\%\\_off\\\\x%"))
    assertEquals(CatalogSearch.matchAll, "%")
  }

  test("matches is a case-insensitive substring of name or sku") {
    val s = CatalogSearch.from(Some("SUB")).toOption.flatten.get
    assert(s.matches("Rolex Submariner", "watch-rolex"))
    assert(s.matches("Rolex", "watch-sub-1"))
    assert(!s.matches("Rolex Daytona", "watch-rolex-daytona"))
    val literal = CatalogSearch.from(Some("50%")).toOption.flatten.get
    assert(literal.matches("Save 50% now", "x"))
    assert(!literal.matches("Save 500 now", "x"))
  }
}
