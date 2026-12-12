import { ForiWaiting } from "../src/components/fori/experience";
import { Redirect } from "expo-router";
import { useApiSession } from "../src/api/session";
import { FormScreen } from "../src/components/forms";
import { T } from "../src/components/Text";
import { PrimaryButton, ScreenHeader } from "../src/components/ui";
import { t, useLanguage } from "../src/i18n";
import { launchRoute } from "../src/features/account/flow";

/** After the splash: Home if already signed in (any sign-in method), otherwise the welcome screen. */
export default function Index() {
  useLanguage();
  const { status, retryStorage } = useApiSession();
  if (status === "storageError") {
    return (
      <FormScreen footer={<PrimaryButton label={t("account.retry")} onPress={retryStorage} />}>
        <ScreenHeader title={t("auth.storageErrorTitle")} />
        <T>{t("auth.storageReadError")}</T>
      </FormScreen>
    );
  }
  const route = launchRoute(status);
  return route ? <Redirect href={route} /> : <ForiWaiting />;
}
