// SPDX-License-Identifier: MIT

package catalogservice.domain

import munit.FunSuite

class CatalogStatusSuite extends FunSuite {

  test("statuses render as their wire values") {
    assertEquals(
      CatalogStatus.values.toList.map(_.wire),
      List("active", "retired")
    )
  }

  test("parse reads each wire value back") {
    CatalogStatus.values.foreach(s =>
      assertEquals(CatalogStatus.parse(s.wire), Some(s))
    )
  }

  test("parse rejects anything else, case-sensitively") {
    List("", "Active", "deleted", "all").foreach(v =>
      assertEquals(CatalogStatus.parse(v), None)
    )
  }

  test("rules: an absent status is left unchanged") {
    assertEquals(CatalogRules.status(None), Right(None))
  }

  test("rules: a known status is accepted") {
    assertEquals(
      CatalogRules.status(Some("retired")),
      Right(Some(CatalogStatus.Retired))
    )
  }

  test("rules: an unknown status is rejected with the shared message") {
    assertEquals(
      CatalogRules.status(Some("deleted")),
      Left(InvalidCatalog("status must be one of active, retired"))
    )
    assertEquals(
      CatalogRules.invalidStatusMessage,
      "status must be one of active, retired"
    )
  }

  test("filter defaults to active when absent") {
    assertEquals(
      CatalogStatusFilter.from(None),
      Right(CatalogStatusFilter.Only(CatalogStatus.Active))
    )
  }

  test("filter accepts active, retired and all") {
    assertEquals(
      CatalogStatusFilter.from(Some("retired")),
      Right(CatalogStatusFilter.Only(CatalogStatus.Retired))
    )
    assertEquals(
      CatalogStatusFilter.from(Some("all")),
      Right(CatalogStatusFilter.All)
    )
  }

  test("filter rejects anything else") {
    assertEquals(
      CatalogStatusFilter.from(Some("deleted")),
      Left(InvalidStatusFilter)
    )
  }

  test("filter wire values round-trip") {
    List("active", "retired", "all").foreach(v =>
      assertEquals(CatalogStatusFilter.from(Some(v)).map(_.wire), Right(v))
    )
  }
}
