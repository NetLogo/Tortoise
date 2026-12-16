// (C) Uri Wilensky. https://github.com/NetLogo/Tortoise

package org.nlogo.tortoise.compiler.utils

final case class NonEmptyList[+A](head: A, tail: List[A]) {

  def toList: List[A] =
    head :: tail

  def map[B](f: (A) => B): NonEmptyList[B] =
    NonEmptyList(f(head), tail.map(f))

  def append[B >: A](that: NonEmptyList[B]): NonEmptyList[B] =
    NonEmptyList(head, tail ++ that.toList)

  // This matches how scalaz did `toString` to keep error messages unchanged.  -Jeremy B December 2026
  override def toString: String =
    toList.mkString("NonEmptyList(", ",", ")")

}

object NonEmptyList {
  def apply[A](head: A): NonEmptyList[A] =
    NonEmptyList(head, Nil)
}

object Validation {

  type ValidationNel[+E, +A] = Either[NonEmptyList[E], A]

  implicit class ValidationOps[A](a: A) {
    def successNel[E]: ValidationNel[E, A] = Right(a)
    def failureNel[B]: ValidationNel[A, B] = Left(NonEmptyList(a))
  }

  private def accumulate[E, A, B](va: ValidationNel[E, A], vb: ValidationNel[E, B]): ValidationNel[E, (A, B)] =
    (va, vb) match {
      case (Right(a),  Right(b))  => Right((a, b))
      case (Left(e1),  Left(e2))  => Left(e1.append(e2))
      case (Left(e1),  _)         => Left(e1)
      case (_,         Left(e2))  => Left(e2)
    }

  def apply2[E, A, B, C](va: ValidationNel[E, A], vb: ValidationNel[E, B])(f: (A, B) => C): ValidationNel[E, C] =
    accumulate(va, vb).map(f.tupled)

  def apply3[E, A, B, C, D](va: ValidationNel[E, A], vb: ValidationNel[E, B], vc: ValidationNel[E, C])
                           (f: (A, B, C) => D): ValidationNel[E, D] =
    accumulate(accumulate(va, vb), vc).map({ case ((a, b), c) => f(a, b, c) })

  def sequence[E, A](vs: Seq[ValidationNel[E, A]]): ValidationNel[E, List[A]] =
    vs.foldRight(List.empty[A].successNel[E])( (v, acc) => accumulate(v, acc).map(_ :: _) )

}
