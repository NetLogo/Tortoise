// (C) Uri Wilensky. https://github.com/NetLogo/Tortoise

package org.nlogo.tortoise.compiler

import
  JsOps.{ jsArrayString, jsFunction, jsString, sanitizeNil, thunkifyFunction, thunkifyProcedure }

import
  org.nlogo.core.{ Color, Pen }

import
  org.nlogo.tortoise.compiler.utils.NonEmptyList

import
  TortoiseSymbol.{ JsDeclare, JsStatement, JsRequire }

import
  WidgetCompilation.UpdateableCompilation

object PlotCompiler {

  trait PlotComponentRendition
  case class ErrorAlert(messages: Seq[String])       extends PlotComponentRendition
  case class SuccessfulComponent(plotObject: String) extends PlotComponentRendition

  def formatPlots(widgets: Seq[CompiledWidget]): Seq[TortoiseSymbol] = {

    val plotObjects =
      formatObjects(widgets.collect { case cp: CompiledPlot => cp }.map(_.renderJS), jsArrayString(_))

    Seq(
      JsRequire("PenBundle", "engine/plot/pen"),
      JsRequire("Plot",      "engine/plot/plot"),
      JsRequire("PlotOps",   "engine/plot/plotops"),

      JsDeclare("modelPlotOps", getOrElse("modelConfig.plotOps")("{}"), Seq("modelConfig")),

      JsStatement(
        "modelConfig.plots",
        s"modelConfig.plots = $plotObjects;",
        Seq("PenBundle", "Plot", "PlotOps", "modelConfig", "modelPlotOps")))
  }

  private def formatObjects(
    renditions:         Seq[PlotComponentRendition],
    aggregateSuccesses: Seq[String] => String): String =
    aggregateSuccesses(renditions.collect { case sp: SuccessfulComponent => sp.plotObject })

  implicit class RichCompiledPlot(compiledPlot: CompiledPlot) {
    import compiledPlot.{ cleanDisplay, plotWidgetCompilation }

    def renderJS: PlotComponentRendition =
      plotWidgetCompilation.fold(
        showPlotErrors,
        pwc => constructNewPlot(pwc.compiledSetupCode, pwc.compiledUpdateCode, pwc.compiledPens))

    private def constructNewPlot(compiledSetup: String,
                                compiledUpdate: String,
                                compiledPens:   Seq[CompiledPen]): SuccessfulComponent = {
      import compiledPlot.plot._

      val noop         = thunkifyProcedure("")
      val arity2Noop   = thunkifyFunction(noop)
      val emptyPlotOps = s"new PlotOps($noop, $noop, $noop, $arity2Noop, $arity2Noop, $arity2Noop, $arity2Noop)"

      val plotPens = formatObjects(compiledPens.map(renderPen), jsArrayString(_, "\n"))

      val args: Seq[String] =
        Seq("name", "pens", "plotOps"
        , jsString(sanitizeNil(xAxis.getOrElse(""))), jsString(sanitizeNil(yAxis.getOrElse("")))
        , legendOn.toString, autoPlotX.toString, autoPlotY.toString
        , xmin.toString, xmax.toString, ymin.toString, ymax.toString
        , "setup", "update"
        )

      val plotConstructor =
        s"""|var name    = '$cleanDisplay';
            |var plotOps = ${getOrElse("modelPlotOps[name]")(emptyPlotOps)};
            |var pens    = $plotPens;
            |var setup   = $compiledSetup;
            |var update  = $compiledUpdate;
            |return new Plot(${args.mkString(", ")});""".stripMargin

      SuccessfulComponent(s"(${jsFunction(body = plotConstructor)})()")

    }

    private def showPlotErrors(es: NonEmptyList[Exception]): ErrorAlert =
      ErrorAlert(es.map(_.getMessage).toList)

    def renderPen(compiledPen: CompiledPen): PlotComponentRendition = {
      def constructNewPen(pen: Pen)(compilation: UpdateableCompilation): SuccessfulComponent = {
        import pen._

        val state  =
          s"new PenBundle.State(${Color.getClosestColorNumberByARGB(color)}, $interval, ${displayModeToJS(mode)})"
        val penArgs = Seq(s"'$display'", "plotOps.makePenOps", "false", state, compilation.compiledSetupCode, compilation.compiledUpdateCode)
        SuccessfulComponent(s"new PenBundle.Pen(${penArgs.mkString(", ")})")
      }

      def displayModeToJS(mode: Int): String =
        s"PenBundle.DisplayMode.${mode match {
          case 0 => "Line"
          case 1 => "Bar"
          case 2 => "Point"
          case _ => "Line"
        }}"

      def showPenErrors(pen: Pen)(ces: NonEmptyList[Exception]): ErrorAlert =
        ErrorAlert(pen.display +: ces.map(_.getMessage).toList)

      compiledPen.updateableCompilation.fold(showPenErrors(compiledPen.pen), constructNewPen(compiledPen.pen))
    }
  }

  private def getOrElse(expr: String)(`default`: String): String =
    s"""(typeof $expr !== "undefined" && $expr !== null) ? $expr : ${`default`}"""

}
