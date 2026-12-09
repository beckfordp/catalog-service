// SPDX-License-Identifier: MIT

package catalogservice

import munit.FunSuite

class OperatorAuthSuite extends FunSuite {

  private val auth = OperatorAuth(Some("secret-token"), "dev-operator")

  test("a matching bearer token yields the operator id") {
    assertEquals(
      auth.requireOperator(Some("Bearer secret-token")),
      Right("dev-operator")
    )
  }

  test("the scheme is case-insensitive and surrounding space is trimmed") {
    assertEquals(
      auth.requireOperator(Some("bearer  secret-token ")),
      Right("dev-operator")
    )
  }

  test(
    "a missing header, other scheme, bare scheme or wrong token is rejected"
  ) {
    List(
      None,
      Some("Basic secret-token"),
      Some("Bearer"),
      Some("Bearer "),
      Some("Bearer wrong-token"),
      Some("secret-token")
    ).foreach(header =>
      assertEquals(
        auth.requireOperator(header),
        Left(OperatorUnauthorized),
        header
      )
    )
  }

  test("with no token configured every write is rejected") {
    assertEquals(
      OperatorAuth.disabled.requireOperator(Some("Bearer dev-operator-token")),
      Left(OperatorUnauthorized)
    )
  }

  test("fromConfig trims and treats a blank token as disabled") {
    assertEquals(
      OperatorAuth.fromConfig(OperatorAuthConfig(Some(" t "), " op ")),
      OperatorAuth(Some("t"), "op")
    )
    assertEquals(
      OperatorAuth.fromConfig(OperatorAuthConfig(Some("  "), "op")).token,
      None
    )
  }
}
