import {
  BookOpen,
  Database,
  Download,
  Languages,
  WifiOff
} from "lucide-react";
import { getTranslations, setRequestLocale } from "next-intl/server";
import { Link } from "@/i18n/navigation";
import { FeatureGrid } from "@/components/FeatureGrid";
import { SectionHeader } from "@/components/SectionHeader";
import { pageMetadata } from "@/lib/seo";
import type { Feature } from "@/data/site";
import type { LucideIcon } from "lucide-react";

type StoryLibraryPageProps = {
  params: Promise<{ locale: string }>;
};

type StoryLibraryFeatureDef = {
  id: string;
  icon: LucideIcon;
};

const featureDefs: StoryLibraryFeatureDef[] = [
  { id: "offline", icon: WifiOff },
  { id: "chapter", icon: Database },
  { id: "languages", icon: Languages }
];

const stepDefs = ["choose", "apply", "read"];

export async function generateMetadata({ params }: StoryLibraryPageProps) {
  const { locale } = await params;
  const t = await getTranslations({ locale, namespace: "storyLibrary" });
  return pageMetadata(locale, "story-library", {
    title: t("title"),
    description: t("description")
  });
}

export default async function StoryLibraryPage({ params }: StoryLibraryPageProps) {
  const { locale } = await params;
  setRequestLocale(locale);
  const t = await getTranslations("storyLibrary");

  const features: Feature[] = featureDefs.map((def) => ({
    ...def,
    title: t(`features.${def.id}.title`),
    body: t(`features.${def.id}.body`)
  }));

  return (
    <>
      <section className="page-hero">
        <div className="page-hero-inner">
          <p className="eyebrow">{t("eyebrow")}</p>
          <h1>{t("h1")}</h1>
          <p className="story-library-lede">{t("lede")}</p>
          <div className="hero-actions">
            <Link className="primary-button" href="/download">
              <Download size={18} aria-hidden="true" />
              {t("download")}
            </Link>
            <Link className="secondary-button" href="/guide">
              <BookOpen size={18} aria-hidden="true" />
              {t("guide")}
            </Link>
          </div>
        </div>
      </section>

      <section className="section">
        <SectionHeader
          eyebrow={t("featuresEyebrow")}
          title={t("featuresTitle")}
          body={t("featuresBody")}
        />
        <FeatureGrid items={features} />
      </section>

      <section className="section section-band">
        <SectionHeader
          eyebrow={t("howEyebrow")}
          title={t("howTitle")}
          body={t("howBody")}
        />
        <div className="docs-step-list">
          {stepDefs.map((step, index) => (
            <div className="docs-step" key={step}>
              <div className="docs-step-number">{index + 1}</div>
              <div className="docs-step-body">
                <h3>{t(`steps.${step}.title`)}</h3>
                <p>{t(`steps.${step}.body`)}</p>
              </div>
            </div>
          ))}
        </div>
      </section>

      <section className="section">
        <SectionHeader
          eyebrow={t("sourceEyebrow")}
          title={t("sourceTitle")}
          body={t("sourceBody")}
        />
      </section>
    </>
  );
}
