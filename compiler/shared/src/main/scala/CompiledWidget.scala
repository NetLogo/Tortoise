// (C) Uri Wilensky. https://github.com/NetLogo/Tortoise

package org.nlogo.tortoise.compiler

import
  json.{ JsonWritable, JsonWriter, TortoiseJson, WidgetToJson },
    TortoiseJson.{ fields, JsArray, JsBool, JsInt, JsObject, JsString },
    WidgetToJson.widget2Json
import
  org.nlogo.core.{ CompilerException, Pen, Plot, Widget }

import
  org.nlogo.tortoise.compiler.json.PenWriter

import
  org.nlogo.tortoise.compiler.{
    PlotWidgetCompilationWriter,
    SliderCompilationWriter,
    SourceCompilationWriter,
    UpdateableCompilationWriter
  }

import
  org.nlogo.tortoise.compiler.utils.{ NonEmptyList, Validation },
    Validation.ValidationNel

import
  scala.language.implicitConversions

import
  WidgetCompilation.{ PlotWidgetCompilation, UpdateableCompilation }

case class CompiledWidget(widgetData: Widget, widgetCompilation: ValidationNel[Exception, WidgetCompilation])

class CompiledPlot(val plot:               Plot,
                   val cleanDisplay:       String,
                   val plotWidgetCompilation: ValidationNel[Exception, PlotWidgetCompilation])
  extends CompiledWidget(plot, plotWidgetCompilation)

case class CompiledPen(pen: Pen, updateableCompilation: ValidationNel[Exception, UpdateableCompilation])

object CompiledWidget {

  def compiledWidgetToJson(compiledWidget: CompiledWidget): JsObject = {
    val javascriptObject = compiledWidget.widgetData.toJsonObj
    compiledWidget.widgetCompilation.fold(
      decorateFailure(javascriptObject),
      decorateSuccess(javascriptObject))
  }

  implicit def compiledWidget2Json(compiledWidget: CompiledWidget): JsonWritable =
    new JsonWritable {
      def toJsonObj = compiledWidgetToJson(compiledWidget)
    }

  implicit object compiledPen2Json extends JsonWriter[CompiledPen] {
    def apply(compiledPen: CompiledPen): TortoiseJson = {
      val javascriptObject = PenWriter(compiledPen.pen).asInstanceOf[JsObject]
      compiledPen.updateableCompilation.fold(
        decorateFailure(javascriptObject),
        decorateSuccess(javascriptObject))
    }
  }

  implicit object compiledPens2Json extends JsonWriter[Seq[CompiledPen]] {
    def apply(compiledPens: Seq[CompiledPen]): TortoiseJson =
      JsArray(compiledPens.map(compiledPen2Json(_)))
  }

  implicit object compiledWidgets2Json extends JsonWriter[Seq[CompiledWidget]] {
    def apply(l: Seq[CompiledWidget]): TortoiseJson = JsArray(l.map(_.toJsonObj))
  }

  private def decorateFailure(javascriptObject: JsObject)(errors: NonEmptyList[Exception]): JsObject =
    JsObject(
      javascriptObject.props ++
      fields(
        "compilation" -> JsObject(fields(
          "success"  -> JsBool(false),
          "messages" -> JsArray(errors.toList.map(WidgetCompilation.compileError2Json.apply))))))

  private def decorateSuccess(javascriptObject: JsObject)(success: WidgetCompilation): JsObject =
    JsObject(
      WidgetCompilation.widgetCompilation2Json(success).asInstanceOf[JsObject].props ++
      javascriptObject.props ++
      fields(
        "compilation" -> JsObject(fields(
          "success"  -> JsBool(true),
          "messages" -> JsArray(Seq())))))
}

sealed trait WidgetCompilation {
  import WidgetCompilation.NamedFunction

  def compiledElements: Seq[NamedFunction] = Seq()

  def fold[T](init: T)(f: (T, NamedFunction) => T): T =
    compiledElements.foldLeft(init)(f)
}

object WidgetCompilation {
  type CompiledStringV = ValidationNel[Exception, String]

  type NamedFunction = (String, String)

  case object NotCompiled extends WidgetCompilation
  case class SourceCompilation(
    compiledSource: String) extends WidgetCompilation {
    override def compiledElements: Seq[NamedFunction] = Seq(
      "compiledSource" -> compiledSource)
  }
  case class UpdateableCompilation(
    compiledSetupCode: String,
    compiledUpdateCode: String) extends WidgetCompilation {
      override def compiledElements: Seq[NamedFunction] =
        Seq("compiledSetupCode"  -> compiledSetupCode,
            "compiledUpdateCode" -> compiledUpdateCode)
    }
  case class PlotWidgetCompilation(
    compiledSetupCode: String,
    compiledUpdateCode: String,
    compiledPens: Seq[CompiledPen]) extends WidgetCompilation {
      override def compiledElements: Seq[NamedFunction] =
        Seq("compiledSetupCode"  -> compiledSetupCode,
            "compiledUpdateCode" -> compiledUpdateCode)
  }
  case class SliderCompilation(
    compiledMin: String,
    compiledMax: String,
    compiledStep: String) extends WidgetCompilation {
      override def compiledElements: Seq[NamedFunction] =
        Seq("compiledMin"  -> compiledMin,
            "compiledMax"  -> compiledMax,
            "compiledStep" -> compiledStep)
  }

  implicit object compileError2Json extends JsonWriter[Throwable] {
    def apply(ex: Throwable): TortoiseJson =
      ex match {
        case widgetException: WidgetCompilerException =>
          JsObject(fields(
            "message" -> JsString(widgetException.getMessage),
            "start"   -> JsInt(widgetException.start),
            "end"     -> JsInt(widgetException.end),
            "widget"  -> JsString(widgetException.widgetName),
            "field"   -> JsString(widgetException.widgetField)))
        case compilerException: CompilerException =>
          JsObject(fields(
            "message" -> JsString(compilerException.getMessage),
            "start"   -> JsInt(compilerException.start),
            "end"     -> JsInt(compilerException.end)))
        case otherException                       =>
          JsObject(fields(
            "message" -> JsString(otherException.getMessage)))
      }
  }

  implicit object widgetCompilation2Json extends JsonWriter[WidgetCompilation] {
    def apply(widgetCompilation: WidgetCompilation): TortoiseJson =
      widgetCompilation match {
        case NotCompiled              => JsObject(fields())
        case s: SourceCompilation     => SourceCompilationWriter(s)
        case u: UpdateableCompilation => UpdateableCompilationWriter(u)
        case p: PlotWidgetCompilation => PlotWidgetCompilationWriter(p)
        case s: SliderCompilation     => SliderCompilationWriter(s)
      }
  }
}
