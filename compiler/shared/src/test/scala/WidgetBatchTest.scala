// (C) Uri Wilensky. https://github.com/NetLogo/Tortoise

package org.nlogo.tortoise.compiler

import
  org.nlogo.core.{ AgentKind, CompilerException, Model, Widget },
    AgentKind.Turtle

import
  org.scalatest.funsuite.AnyFunSuite

import
  json.WidgetSamples.{ buttonWithName, monitor, plot, reporterSlider, view }

import
  utils.Validation.ValidationOps

import
  CompilerFlags.WidgetPropagation

class WidgetBatchTest extends AnyFunSuite {

  private val compiler = new Compiler()

  private val code =
    """|globals [ g ]
       |to setup clear-all end
       |to-report thing report 7 end""".stripMargin

  private val goodWidgets: Seq[Widget] = Seq(
    view
  , reporterSlider.copy(min = "thing", max = "count turtles + g", step = "0.5")
  , monitor.copy(source = Some("thing * 2"))
  , monitor.copy(display = Some("other"), source = Some("[ who ] of turtles"))
  , buttonWithName.copy(source = Some("setup"))
  , buttonWithName.copy(display = Some("turtle button"), source = Some("fd 1 rt thing"), buttonKind = Turtle)
  , plot.copy(setupCode = "", updateCode = "plot thing", pens = List(plot.pens.head.copy(setupCode = "", updateCode = "plot g")))
  )

  private val badWidgets: Seq[Widget] = Seq(
    monitor.copy(display = Some("bad monitor"), source = Some("count nonexistent-thing"))
  , monitor.copy(display = Some("empty monitor"), source = Some(""))
  , buttonWithName.copy(display = Some("bad turtle button"), source = Some("fd 1 foobar"), buttonKind = Turtle)
  , monitor.copy(display = Some("sneaky"), source = Some("1\n) __done end\nto-report sneaky report ( 2"))
  , monitor.copy(display = Some("unclosed"), source = Some("[ who ] of turtles with [ xcor > 0"))
  )

  private def model(widgets: Seq[Widget]): Model =
    Model(code = code, widgets = widgets.toList)

  private def snippetByOneCompilation(m: Model): Seq[CompiledWidget] = {
    val compilation = compiler.compileProcedures(m)(using CompilerFlags.Default)
    val (procs, prog) = (compilation.procedures, compilation.program)
    def validated(f: String => String)(logo: String) =
      try f(logo).successNel[Exception]
      catch { case ex: CompilerException => ex.failureNel[String].left.map(_.map(e => e: Exception)) }
    val commandFlags = CompilerFlags.Default.copy(propagationStyle = WidgetPropagation)
    new WidgetCompiler(
      validated(compiler.compileCommands(_, procs, prog)(using commandFlags))
    , validated(compiler.compileReporter(_, procs, prog))
    ).compileWidgets(m.widgets)
  }

  private def assertMatchesOneAtATime(widgets: Seq[Widget]): Unit = {
    val m        = model(widgets)
    val actual   = compiler.compileProcedures(m)(using CompilerFlags.Default).widgets
    val expected = snippetByOneCompilation(m)
    assertResult(WidgetCompiler.formatWidgets(expected))(WidgetCompiler.formatWidgets(actual))
    ()
  }

  private def batchFor(widgets: Seq[Widget]): compiler.WidgetBatch = {
    val m           = model(widgets)
    val compilation = compiler.compileProcedures(m)(using CompilerFlags.Default)
    val flags       = CompilerFlags.Default.copy(propagationStyle = WidgetPropagation)
    compiler.compileWidgetBatch(m.widgets, compilation.procedures, compilation.program, flags)(using CompilerFlags.Default)
  }

  test("valid widgets compile the same in a batch as one at a time") {
    assertMatchesOneAtATime(goodWidgets)
  }

  test("valid widgets are all compiled by the batch") {
    val (commands, reporters) = WidgetCompiler.sources(goodWidgets)
    val batch                 = batchFor(goodWidgets)
    assert(batch.commands.keySet  == commands.toSet)
    assert(batch.reporters.keySet == reporters.toSet)
  }

  test("widgets with errors report the same errors as one at a time") {
    assertMatchesOneAtATime(goodWidgets ++ badWidgets)
  }

  test("a single error sends every widget back to compiling on its own") {
    val batch = batchFor(goodWidgets :+ badWidgets.head)
    assert(batch.commands.isEmpty && batch.reporters.isEmpty)
  }

}
