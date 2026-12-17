// (C) Uri Wilensky. https://github.com/NetLogo/Tortoise

package org.nlogo.tortoise.compiler

import
  JavascriptObject.JsFunction

import json.TortoiseJson.JsObject

import
  JsOps.{ jsArrayString, sanitizeNil, thunkifyFunction, thunkifyProcedure }

import
  org.nlogo.core.{ Button, CompilerException, Dump, Monitor, Pen, Plot, Slider, Widget }

import
  org.nlogo.tortoise.compiler.utils.CompilerErrors

import
  org.nlogo.tortoise.compiler.utils.Validation,
    Validation.{ ValidationOps, ValidationNel }

import
  WidgetCompilation._

import
  WidgetCompiler.{ ExceptionValidation, ValidationContextualizer }


class WidgetCompiler(
  compileCommand:       String => CompiledStringV,
  compileReporterFully: String => CompiledStringV
) {

  // Most slider bounds are plain numbers, and they waste time going through a full front-end compile.
  // So we skip that and format the number the same way the compiler formats a literal.
  // -Jeremy B December 2026
  private def compileReporter(logo: String): CompiledStringV =
    WidgetCompiler.numericLiteral(logo).map( (n) => Right(n) ).getOrElse(compileReporterFully(logo))

  def compileWidgets(widgets: Seq[Widget]): Seq[CompiledWidget] = {
    validatePlots(widgets)
    widgets.map(compileWidget)
  }

  private def compileWidget(w: Widget): CompiledWidget =
    w match {
      case p: Plot    =>
        val cleanDisplay = sanitizeNil(p.display.getOrElse(""))

        val compiledSetup  = compileInPlotContext(p.setupCode,  cleanDisplay).contextualizeError("plot", cleanDisplay, "setup")
        val compiledUpdate = compileInPlotContext(p.updateCode, cleanDisplay).contextualizeError("plot", cleanDisplay, "update")

        val compilation =
          Validation.apply2(compiledSetup, compiledUpdate)(
            PlotWidgetCompilation(_, _, p.pens.map(compilePen(cleanDisplay))))
        new CompiledPlot(p, cleanDisplay, compilation)

      case b: Button  => CompiledWidget(b, compileButton(b))
      case m: Monitor => CompiledWidget(m, compileMonitor(m))
      case s: Slider  => CompiledWidget(s, compileSlider(s))
      case _          => CompiledWidget(w, NotCompiled.successNel)
    }

  private def validatePlots(widgets: Seq[Widget]): Unit = {
    val plots = widgets.flatMap({
      case p: Plot => Some(p)
      case _       => None
    })
    val invalidPlots = plots.groupBy( (p) => p.display ).filter(_._2.size > 1)
    if (invalidPlots.nonEmpty) {
      val message =
        s"Having multiple plots with same display name is not supported. Duplicate names detected: ${invalidPlots.keys.mkString(", ")}"
      CompilerErrors.failCompilation(message)
    }
  }

  private def compileButton(b: Button): ValidationNel[Exception, SourceCompilation] = {
    // Returns the wrapped source along with the length of what we put in front of the user's code, so an error in it
    // can be reported against the button's own source.  -Jeremy B September 2026
    def askWithKind(kind: String)(command: String): (String, Int) = {
      def fail(kind: String): Nothing =
        throw new IllegalArgumentException(s"This type of agent cannot be asked: $kind")

      def askBlock(agents: String, checkAllDead: Boolean)(logoAsk: String): (String, Int) = {
        val (prefix, suffix) =
          if (!checkAllDead) {
            (s"ask $agents [ ", " ]")
          } else {
            (s"ifelse count $agents = 0 [ stop ] [ ask $agents [ ", " ] ]")
          }
        (s"$prefix$logoAsk$suffix", prefix.length)
      }

      val kindToAgentSetString = Map[String, String => (String, Int)](
        "OBSERVER" -> ( (command: String) => (command, 0) ),
        "TURTLE"   -> askBlock("turtles", true),
        "PATCH"    -> askBlock("patches", false),
        "LINK"     -> askBlock("links",   true)
      )

      kindToAgentSetString.getOrElse(kind, fail(kind)).apply(command)
    }

    def sanitizeSource(s: String) =
      s.replace("\\n", "\n").replace("\\\\", "\\").replace("\\\"", "\"")

    // Sanitize before wrapping, not after.  Unescaping shortens the source, so doing it second would leave the offsets
    // pointing into a string that no longer exists.  The wrapper has no escapes of its own, so this is otherwise the
    // same text as before.  -Jeremy B September 2026
    val sanitized       = sanitizeSource(b.source.getOrElse(""))
    val (asked, offset) = askWithKind(b.buttonKind.toString.toUpperCase)(sanitized)
    compileCommand(asked)
      .left.map(_.map {
        case ce: CompilerException => SourceRebaser.rebase(ce, offset)
        case e                     => e
      })
      .contextualizeError("button", b.display.orElse(b.source).getOrElse(""), "source")
      .map(SourceCompilation.apply)
  }

  private def compileMonitor(m: Monitor): ExceptionValidation[SourceCompilation] =
    compileReporter(m.source.getOrElse(""))
      .map( (f) => s"ProcedurePrims.rng.withAux(${thunkifyFunction(f)})" )
      .contextualizeError("monitor", m.display.orElse(m.source).getOrElse(""), "reporter")
      .map(SourceCompilation.apply)

  private def compileSlider(s: Slider): ExceptionValidation[SliderCompilation] = {
    def sliderError(name: String, reporter: String): ExceptionValidation[String] =
      compileReporter(reporter)
        .map( (f) => s"ProcedurePrims.rng.withAux(${thunkifyFunction(f)})" )
        .contextualizeError("slider", s.display.getOrElse(s.varName), name)

    val min  = sliderError("min",  s.min)
    val max  = sliderError("max",  s.max)
    val step = sliderError("step", s.step)

    Validation.apply3(min, max, step)(SliderCompilation.apply)
  }

  private def compilePen(ownerName: String)(pen: Pen): CompiledPen = {
    def comp(name: String, code: String) =
      compileInPlotContext(code, ownerName, Option(pen.display))
        .contextualizeError("pen", Option(pen.display).getOrElse(""), name)

    val setup  = comp("setup",  pen.setupCode)
    val update = comp("update", pen.updateCode)

    new CompiledPen(pen, Validation.apply2(setup, update)(UpdateableCompilation.apply))
  }

  private def compileInPlotContext(code: String, plotNameRaw: String, penNameOpt: Option[String] = None): CompiledStringV = {
    val penName       = penNameOpt map (name => s"'$name'") getOrElse "undefined"
    val inPlotContext = (f: String) => s"ProcedurePrims.runInPlotContext('$plotNameRaw', $penName, $f)"
    if (code.trim.isEmpty)
      thunkifyProcedure("").successNel
    else
      compileCommand(code) map thunkifyProcedure map
        (inPlotContext andThen thunkifyFunction)
  }
}

object WidgetCompiler {
  type ExceptionValidation[T] = ValidationNel[Exception, T]

  private val NumberPattern = """\s*-?\d+(\.\d+)?\s*""".r

  private[compiler] def numericLiteral(logo: String): Option[String] =
    logo match {
      case NumberPattern(_) =>
        val d = logo.trim.toDouble
        if (math.abs(d) < 9007199254740992d)
          Some(Dump.logoObject(Double.box(d), readable = true, exporting = false))
        else
          None
      case _ =>
        None
    }

  def sources(widgets: Seq[Widget]): (Seq[String], Seq[String]) = {
    val commands  = scala.collection.mutable.ArrayBuffer[String]()
    val reporters = scala.collection.mutable.ArrayBuffer[String]()
    def record(into: scala.collection.mutable.ArrayBuffer[String])(logo: String): CompiledStringV = {
      into += logo
      Right("")
    }
    new WidgetCompiler(record(commands), record(reporters)).compileWidgets(widgets)
    (commands.distinct.toSeq, reporters.distinct.toSeq)
  }

  val monitorRenames = Map(
    "compiledSource" -> "reporter")

  val sliderRenames = Map(
    "compiledMin"  -> "getMin",
    "compiledMax"  -> "getMax",
    "compiledStep" -> "getStep")

  def formatWidgets(cws: Seq[CompiledWidget]): String =
    jsArrayString(cws.map(formatWidget(_).toJsString), "\n")

  def formatWidget(compiledWidget: CompiledWidget): JavascriptObject = {
      val javascriptObject =
        new JavascriptObject().addObjectProperties(compiledWidget.toJsonObj.asInstanceOf[JsObject])

      compiledWidget match {
        case CompiledWidget(_: Monitor, Right(comp: SourceCompilation)) =>
          comp.fold(javascriptObject)(addCompiledField(monitorRenames))
        case CompiledWidget(_:  Slider,  Right(comp: SliderCompilation)) =>
          comp.fold(javascriptObject)(addCompiledField(sliderRenames))
        case _ => javascriptObject
      }
    }

  private def addCompiledField(fnNames: Map[String, String])
    (javascriptObject: JavascriptObject, compileResult: (String, String)) =
    compileResult match {
      case (fieldName, body) =>
        javascriptObject.addFunction(fnNames(fieldName), JsFunction(Seq(), Seq(s"return $body;")))
    }

  implicit class ValidationContextualizer(validation: CompiledStringV) {
    def contextualizeError(widgetType: String, widgetName: String, widgetField: String): CompiledStringV = {
      val context = s"$widgetType '$widgetName' - $widgetType.$widgetField"
      validation.left.map(_.map {
        case ce: CompilerException =>
          new WidgetCompilerException( s"$context: ${ce.getMessage}", ce.start, ce.end, ce.filename
                                     , widgetType, widgetName, widgetField)
        case e =>
          new Exception(s"$context: ${e.getMessage}")
      })
    }
  }
}
