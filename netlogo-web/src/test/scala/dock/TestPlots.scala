// (C) Uri Wilensky. https://github.com/NetLogo/Tortoise

package org.nlogo.tortoise.nlw
package dock

import org.nlogo.core.{ Model, Pen, Plot, View }

class TestPlots extends DockingSuite {

  val model = Model(
    code =
      """|to-report sweep
         |  report n-values 991 [ i -> (i + 10) / 100 ]
         |end
         |
         |to-report y-max-after [ low high y ]
         |  clear-plot
         |  set-plot-y-range low high
         |  plot y
         |  report plot-y-max
         |end
         |
         |to-report y-min-after [ low high y ]
         |  clear-plot
         |  set-plot-y-range low high
         |  plot y
         |  report plot-y-min
         |end
         |
         |to-report x-max-after [ low high x ]
         |  clear-plot
         |  set-plot-x-range low high
         |  plotxy x 0
         |  report plot-x-max
         |end
         |
         |to-report x-min-after [ low high x ]
         |  clear-plot
         |  set-plot-x-range low high
         |  plotxy x 0
         |  report plot-x-min
         |end
         |
         |to-report histogram-y-max-after [ y ]
         |  clear-plot
         |  set-plot-x-range 0 10
         |  set-plot-y-range 0 0.01
         |  set-histogram-num-bars 10
         |  histogram n-values round (y * 100) [ 5 ]
         |  report plot-y-max
         |end
         |""".stripMargin
  , widgets = List(
      View.square(1)
    , Plot(display = Some("p"), pens = List(Pen(display = "pen")))
    )
  )

  test("autoscaled y limits") { implicit fixture => import fixture._
    openModel(model)
    testCommand("set-current-plot \"p\"")
    compare("map [ y -> y-max-after 0 0.01 y ] sweep")
    compare("map [ y -> y-min-after -0.01 0 (- y) ] sweep")
    compare("map [ y -> y-max-after 3 5 (y + 5) ] sweep")
    compare("map [ y -> y-min-after -2.5 7 (-2.5 - y) ] sweep")
  }

  test("autoscaled x limits") { implicit fixture => import fixture._
    openModel(model)
    testCommand("set-current-plot \"p\"")
    compare("map [ x -> x-max-after 0 0.01 x ] sweep")
    compare("map [ x -> x-min-after -0.01 0 (- x) ] sweep")
    compare("map [ x -> x-max-after 0 10 (x * 1000) ] sweep")
  }

  test("autoscaled histogram limits") { implicit fixture => import fixture._
    openModel(model)
    testCommand("set-current-plot \"p\"")
    compare("map [ y -> histogram-y-max-after y ] sweep")
  }

}
