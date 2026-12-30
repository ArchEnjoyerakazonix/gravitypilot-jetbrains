package dev.gravitypilot.context

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class NotebookContextExtractorTest {

    @Test
    fun `extracts active cell strips base64 image and cleans ANSI traceback`() {
        val sampleIpynb = """
            {
              "cells": [
                {
                  "cell_type": "code",
                  "execution_count": 1,
                  "source": ["import pandas as pd\n", "df = pd.read_csv('data.csv')\n"],
                  "outputs": [
                    {
                      "output_type": "display_data",
                      "data": {
                        "image/png": "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+ip1sAAAAASUVORK5CYII=",
                        "text/plain": "<Figure size 640x480>"
                      }
                    }
                  ]
                },
                {
                  "cell_type": "code",
                  "execution_count": 2,
                  "source": ["df['missing_col'].mean()\n"],
                  "outputs": [
                    {
                      "output_type": "error",
                      "ename": "KeyError",
                      "evalue": "'missing_col'",
                      "traceback": ["\u001B[0;31mKeyError\u001B[0m: 'missing_col'"]
                    }
                  ]
                }
              ]
            }
        """.trimIndent()

        val md = NotebookContextExtractor.extractCompactMarkdown(
            sampleIpynb,
            "analysis.ipynb",
            caretHint = "missing_col"
        )

        assertTrue(md.contains("analysis.ipynb"))
        assertTrue(md.contains("Active Cell #2"))
        assertTrue(md.contains("KeyError: 'missing_col'"))
        assertFalse(md.contains("iVBORw0KGgoAAAANSUhEUg"))
        assertFalse(md.contains("\u001B[0;31m"))
        assertTrue(md.contains("omitted to save context"))
    }
}
